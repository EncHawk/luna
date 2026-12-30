package app.luna.chess.llm

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Environment
import app.luna.chess.core.LunaModelState
import app.luna.chess.core.ModelState
import app.luna.chess.core.ModelStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/**
 * Luna's model on this phone. With Android's "All files access" it lives in the shared folder `Documents/Luna`, which
 * Android leaves alone when the app is deleted; a new installation finds it there once the access is given again.
 * Without it the model lives in the app's own folder (`Android/data/app.luna.chess/files/models`), which survives
 * updates but not deleting the app. It moves to the shared folder as soon as that is allowed.
 *
 * The download itself runs under [ModelDownloadService], so it goes on with the screen off or the app closed.
 */
class LunaModelStore(context: Context, private val scope: CoroutineScope, spec: ModelSpec = LunaModel.SPEC) : ModelStore {
    private val app = context.applicationContext
    private val internal = File(app.filesDir, "models")
    private val ownFolder: File = app.getExternalFilesDir("models") ?: internal
    private val older = listOf(internal, File(app.getExternalFilesDir(null), "")).filter { it != ownFolder }
    private val own = ModelFiles(ownFolder, spec, older)
    /** Only touched while [fileAccess] is on: without storage Android has no path for it. */
    private val shared by lazy { ModelFiles(File(Environment.getExternalStorageDirectory(), SHARED_FOLDER), spec, older) }
    /** Where the model is, or will be downloaded to. Changes only in [locate]. */
    @Volatile private var files = if (fileAccess()) shared else own
    private val prefs = app.getSharedPreferences("luna-model", Context.MODE_PRIVATE)
    private val network = app.getSystemService(ConnectivityManager::class.java)

    private val _model = MutableStateFlow(LunaModelState(spec.catalogEntry(), directory = files.directory.path, shared = files !== own, allowMetered = prefs.getBoolean(METERED, false)))
    override val model: StateFlow<LunaModelState> = _model.asStateFlow()
    /** One file operation at a time: looking, downloading, hashing, importing or deleting. */
    private val lock = Mutex()
    @Volatile private var work: Job? = null
    @Volatile private var networkOk = true
    private val throttle = Throttle()

    val file: File get() = files.model
    fun isVerified(): Boolean = files.isVerified()

    init {
        scope.launch {
            refresh()
            // A download cut short by a reboot, a crash or an update goes on by itself.
            if (_model.value.state != ModelState.READY && prefs.getBoolean(WANTED, false)) runCatching { ModelDownloadService.start(app) }
        }
    }

    private fun set(state: ModelState, bytes: Long = 0, message: String? = null) =
        _model.update { it.copy(state = state, bytes = bytes, bytesPerSecond = 0, message = message) }

    /** Picks the folder for the access Android gives now, and brings along what the app's own folder holds. Needs [lock]. */
    private fun locate() {
        val allowed = fileAccess()
        if (allowed) own.moveTo(shared)
        // A model that could not be moved is used where it is: a copy would need another 5 GB.
        files = if (allowed && (shared.model.isFile || !own.model.isFile)) shared else own
        _model.update { it.copy(directory = files.directory.path, shared = files !== own) }
    }

    private fun idleState() {
        val partial = files.partialBytes()
        if (files.isVerified()) set(ModelState.READY, files.spec.sizeBytes)
        else set(if (partial > 0) ModelState.PAUSED else ModelState.MISSING, partial)
    }

    override suspend fun refresh() = withContext(Dispatchers.IO) {
        if (work?.isActive == true) return@withContext
        lock.withLock {
            locate()
            if (!files.isVerified()) {
                set(ModelState.CHECKING)
                files.findExisting { throttle { set(ModelState.CHECKING, it) } }
            }
            if (files !== own) files.dropCopyIn(own)
            idleState()
        }
    }

    override suspend fun download(allowMetered: Boolean) {
        prefs.edit().putBoolean(WANTED, true).putBoolean(METERED, allowMetered).apply()
        _model.update { it.copy(allowMetered = allowMetered) }
        if (work?.isActive == true) return
        ModelDownloadService.start(app)
    }

    /** The whole download, called by the service. Returns when the model is ready, or the download stopped. */
    internal suspend fun runDownload() = lock.withLock {
        withContext(Dispatchers.IO) { locate() }
        coroutineScope {
            // Moving from Wi-Fi to mobile data must not go on downloading 5 GB.
            val watch = launch { usable().collect { networkOk = it } }
            val job = launch {
                val speed = Speed()
                set(ModelState.CHECKING, files.partialBytes())
                try {
                    ModelDownloader(files, awaitNetwork = ::awaitNetwork, networkAllowed = { networkOk }).run(
                        onProgress = { bytes ->
                            throttle { _model.update { it.copy(state = ModelState.DOWNLOADING, bytes = bytes, bytesPerSecond = speed.at(bytes), message = null) } }
                        },
                        onVerify = { bytes -> throttle { set(ModelState.VERIFYING, bytes) } },
                        onRetry = { why -> set(ModelState.WAITING, files.partialBytes(), "Trying again: $why") },
                    )
                    prefs.edit().putBoolean(WANTED, false).apply()
                    idleState()
                } catch (e: CancellationException) {
                    idleState()
                    throw e
                } catch (e: IOException) {
                    prefs.edit().putBoolean(WANTED, false).apply()
                    set(ModelState.FAILED, files.partialBytes(), e.message ?: "The download failed")
                }
            }
            work = job
            job.join()
            watch.cancel()
        }
    }

    override suspend fun pause() {
        prefs.edit().putBoolean(WANTED, false).apply()
        stopWork()
    }

    private suspend fun stopWork() {
        work?.let { it.cancel(); it.join() }
        work = null
    }

    override suspend fun discardDownload() = withContext(Dispatchers.IO) {
        pause()
        lock.withLock { files.discardPartial(); idleState() }
    }

    override suspend fun importLocal(uri: String) = withContext(Dispatchers.IO) {
        if (files.isVerified()) return@withContext
        pause()
        lock.withLock {
            try {
                val source = app.contentResolver.openInputStream(Uri.parse(uri)) ?: throw IOException("Cannot open that file")
                source.use { input -> files.importFrom(input) { throttle { set(ModelState.VERIFYING, it) } } }
                files.discardPartial()
            } finally {
                idleState()
            }
        }
    }

    override suspend fun verify(): Boolean = withContext(Dispatchers.IO) {
        lock.withLock { files.verify { throttle { set(ModelState.VERIFYING, it) } }.also { idleState() } }
    }

    override suspend fun delete() = withContext(Dispatchers.IO) { lock.withLock { files.delete(); idleState() } }

    // ---- Network ----

    private fun allowed(c: NetworkCapabilities?): Boolean = c != null && c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
        (_model.value.allowMetered || c.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED))

    /** True while the default network may be used for the download. */
    private fun usable(): Flow<Boolean> = callbackFlow {
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) { trySend(allowed(capabilities)) }
            override fun onLost(network: Network) { trySend(false) }
        }
        trySend(allowed(network.getNetworkCapabilities(network.activeNetwork)))
        network.registerDefaultNetworkCallback(callback)
        awaitClose { network.unregisterNetworkCallback(callback) }
    }

    private suspend fun awaitNetwork() {
        if (allowed(network.getNetworkCapabilities(network.activeNetwork))) return
        set(ModelState.WAITING, files.partialBytes(), if (network.activeNetwork == null) "Waiting for a connection" else "Waiting for Wi-Fi")
        usable().first { it }
    }

    private class Throttle(private val everyMs: Long = 300) {
        private var last = 0L
        operator fun invoke(block: () -> Unit) {
            val now = System.nanoTime() / 1_000_000
            if (now - last >= everyMs) { last = now; block() }
        }
    }

    /** Download speed smoothed over the last few updates. */
    private class Speed {
        private var time = 0L
        private var bytes = 0L
        private var rate = 0.0
        fun at(total: Long): Long {
            val now = System.nanoTime()
            if (time != 0L && now > time) {
                val current = (total - bytes) * 1e9 / (now - time)
                rate = if (rate == 0.0) current else rate * 0.8 + current * 0.2
            }
            time = now; bytes = total
            return rate.toLong()
        }
    }

    companion object {
        /** Android's "All files access" for this app. Android throws while the storage is not mounted. */
        fun fileAccess(): Boolean = runCatching { Environment.isExternalStorageManager() }.getOrDefault(false)

        /** Shown to the player and used by `adb push`; see README. */
        private const val SHARED_FOLDER = "Documents/Luna"
        private const val WANTED = "download-wanted"
        private const val METERED = "allow-metered"
    }
}

/** Implemented by the Application, so the service reaches the same store after the system restarts the process. */
interface ModelStoreOwner { val lunaModelStore: LunaModelStore }
