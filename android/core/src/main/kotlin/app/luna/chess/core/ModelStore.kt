package app.luna.chess.core

import kotlinx.coroutines.flow.StateFlow

/**
 * The Luna model file on this phone (Settings → Luna model). The download runs in the background, always continues
 * from what is already there, and never starts when a good copy exists.
 */
interface ModelStore {
    val model: StateFlow<LunaModelState>

    /** Looks for the model again (for example after copying it over USB). */
    suspend fun refresh()

    /** Starts or resumes the download. Without [allowMetered] it waits for Wi-Fi. */
    suspend fun download(allowMetered: Boolean = false)

    /** Stops the download and keeps what arrived. */
    suspend fun pause()

    /** Stops the download and deletes the partial file. */
    suspend fun discardDownload()

    /** Copies a model file the player picked (a `content://` URI). It must be the Luna model. */
    suspend fun importLocal(uri: String)

    /** Hashes the installed file again. */
    suspend fun verify(): Boolean
    suspend fun delete()
}

/** The one model the app runs. */
data class CatalogModel(val file: String, val name: String, val sizeBytes: Long, val quantization: String, val license: String, val url: String)

/** CHECKING: looking for a copy or hashing one. WAITING: the download continues when an allowed network is back. */
enum class ModelState { CHECKING, MISSING, DOWNLOADING, WAITING, PAUSED, VERIFYING, FAILED, READY }

data class LunaModelState(
    val info: CatalogModel,
    val state: ModelState = ModelState.CHECKING,
    /** Bytes downloaded, or hashed while checking. */
    val bytes: Long = 0,
    val bytesPerSecond: Long = 0,
    val directory: String = "",
    /** The model is in a shared folder, which stays when the app is deleted. */
    val shared: Boolean = false,
    /** Why it waits or failed. */
    val message: String? = null,
    val allowMetered: Boolean = false,
) {
    val busy: Boolean get() = state == ModelState.DOWNLOADING || state == ModelState.WAITING || state == ModelState.VERIFYING || state == ModelState.CHECKING
    val fraction: Float get() = if (info.sizeBytes <= 0) 0f else (bytes.toDouble() / info.sizeBytes).toFloat().coerceIn(0f, 1f)
    val etaSeconds: Long? get() = if (bytesPerSecond <= 0) null else (info.sizeBytes - bytes) / bytesPerSecond
}
