package app.luna.chess.engine.android

import android.content.Context
import android.content.res.AssetManager
import app.luna.chess.coach.LunaError
import app.luna.chess.engine.CpuFeatures
import app.luna.chess.engine.EngineInstaller
import app.luna.chess.engine.InstallResult
import app.luna.chess.engine.EngineNet
import app.luna.chess.engine.NetSource
import app.luna.chess.engine.NetSpec
import app.luna.chess.engine.ProcessTransport
import app.luna.chess.engine.StockfishService
import app.luna.chess.engine.UciCommands
import app.luna.chess.engine.analysis.CacheRepository
import app.luna.chess.engine.analysis.InMemoryCacheRepository
import app.luna.chess.engine.maia.MaiaPlayer
import app.luna.chess.engine.uci.EnginePool
import app.luna.chess.engine.uci.UciOptions
import app.luna.chess.engine.uci.UciProcess
import kotlinx.coroutines.CoroutineScope
import java.io.File
import java.io.FileNotFoundException
import java.io.InputStream

/**
 * Reads the net from the install-time asset pack `engine_net` (or a universal APK that contains it).
 * Install-time packs are merged into the app's AssetManager: no Play Core library, no INTERNET (spec 2.7).
 */
class AssetPackNetSource(private val assets: AssetManager) : NetSource {
    override val label = "asset-pack"

    override fun open(net: NetSpec): InputStream? = try {
        assets.open(EngineNet.assetPath(net), AssetManager.ACCESS_STREAMING)
    } catch (_: FileNotFoundException) {
        null
    }
}

/**
 * Starts official Stockfish from `nativeLibraryDir` (spec 2.2 item 5). Since targetSdk 29 apps may not
 * exec files from their data directory, so the executable ships as `jniLibs/arm64-v8a/libstockfish.so` and
 * is extracted by the installer (`useLegacyPackaging = true` in :app).
 */
object StockfishExecutable {
    fun file(context: Context): File = File(context.applicationInfo.nativeLibraryDir, EngineNet.EXECUTABLE)

    /** `filesDir/engine`: the net lives here and Stockfish runs with it as the working directory. */
    fun engineDir(context: Context): File = File(context.filesDir, "engine")

    fun installer(context: Context): EngineInstaller =
        EngineInstaller(engineDir(context), listOf(AssetPackNetSource(context.assets)))

    fun processBuilder(context: Context): ProcessBuilder =
        ProcessBuilder(file(context).path).directory(engineDir(context))

    /**
     * Starts the engine. Call [EngineInstaller.install] first, then send
     * [app.luna.chess.engine.UciCommands.evalFile] before `isready`.
     */
    fun start(context: Context): ProcessTransport = ProcessTransport.start(processBuilder(context))

    /** A busy phone can take many seconds to start a process and read 138 MB. A crash is noticed at once anyway. */
    private const val START_MILLIS = 30_000L

    /**
     * The phone pool: one Stockfish process (spec 2.3), Hash 32 MB, the installed net set by path before
     * `isready`. Threads per job are decided by the caller (spec 2.2 item 7); the process default is [threads].
     */
    fun pool(context: Context, netFile: File, threads: Int = 1, hashMb: Int = 32): EnginePool =
        EnginePool(
            listOf(
                UciProcess(
                    connect = { start(context) },
                    options = UciOptions(threads = threads, hashMb = hashMb, handshakeTimeoutMs = START_MILLIS, setup = listOf(UciCommands.evalFile(netFile))),
                ),
            ),
        )

    /**
     * The app binding (I2): the `asimddp` check, then the net install from the asset pack (or the dev copy in
     * `filesDir/engine`), then the one-process pool. Runs in the background; see [StockfishService].
     */
    fun service(
        context: Context, scope: CoroutineScope, hashMb: suspend () -> Int = { 32 }, cache: () -> CacheRepository = { InMemoryCacheRepository() },
    ): StockfishService {
        val app = context.applicationContext
        return StockfishService(
            scope = scope,
            cache = cache,
            maia = MaiaPlayer { rating -> app.assets.open("maia/maia-$rating.net") },
            cpuSupported = { CpuFeatures.supportsStockfish(runCatching { File("/proc/cpuinfo").readText() }.getOrDefault("")) },
            boot = {
                if (!file(app).isFile) throw LunaError("engine_unavailable", "Stockfish is missing from this build (${EngineNet.EXECUTABLE}).")
                when (val net = installer(app).install()) {
                    is InstallResult.Ready -> pool(app, net.file, hashMb = hashMb()).also { it.start() }
                    is InstallResult.Missing -> throw LunaError(
                        "engine_unavailable",
                        "Stockfish's network file is not installed. Reinstall the app.",
                    )
                    is InstallResult.NoSpace -> throw LunaError(
                        "engine_unavailable",
                        "Not enough free space to install Stockfish's network (needs ${net.neededBytes / 1_000_000} MB, " +
                            "${net.usableBytes / 1_000_000} MB free).",
                    )
                }
            },
        )
    }
}
