package app.luna.chess.engine.android

import android.content.Context
import android.content.res.AssetManager
import app.luna.chess.engine.EngineInstaller
import app.luna.chess.engine.EngineNet
import app.luna.chess.engine.NetSource
import app.luna.chess.engine.NetSpec
import app.luna.chess.engine.ProcessTransport
import app.luna.chess.engine.UciCommands
import app.luna.chess.engine.uci.EnginePool
import app.luna.chess.engine.uci.UciOptions
import app.luna.chess.engine.uci.UciProcess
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

    /**
     * The phone pool: one Stockfish process (spec 2.3), Hash 32 MB, the installed net set by path before
     * `isready`. Threads per job are decided by the caller (spec 2.2 item 7); the process default is [threads].
     */
    fun pool(context: Context, netFile: File, threads: Int = 1, hashMb: Int = 32): EnginePool =
        EnginePool(
            listOf(
                UciProcess(
                    connect = { start(context) },
                    options = UciOptions(threads = threads, hashMb = hashMb, setup = listOf(UciCommands.evalFile(netFile))),
                ),
            ),
        )
}
