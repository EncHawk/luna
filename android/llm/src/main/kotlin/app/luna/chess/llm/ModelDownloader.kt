package app.luna.chess.llm

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** Blocking reads ignore cancellation, so cancelling closes the socket under them. Cancel the returned job when done. */
internal fun CoroutineScope.disconnectOnCancel(connection: HttpURLConnection): Job =
    launch(Dispatchers.IO, CoroutineStart.UNDISPATCHED) {
        try { awaitCancellation() } finally { connection.disconnect() }
    }

/** A failure that another attempt cannot fix (file gone, disk full). */
class DownloadException(message: String) : IOException(message)

/**
 * Downloads the model into `<file>.part` and always continues from the bytes already there: after a pause, a lost
 * connection, a killed app or a new app version. Cancelling the coroutine keeps the partial file.
 */
class ModelDownloader(
    private val files: ModelFiles,
    /** Suspends until a network the user allows is available. */
    private val awaitNetwork: suspend () -> Unit = {},
    /** Checked while reading: false drops the connection (for example after leaving Wi-Fi), then [awaitNetwork] decides. */
    private val networkAllowed: () -> Boolean = { true },
    private val usableSpace: () -> Long = { files.directory.usableSpace },
    private val retryDelayMillis: (attempt: Int) -> Long = { minOf(60_000L, 2_000L shl minOf(it, 5)) },
) {
    /** Returns when the verified model is installed. [onProgress] gets the bytes on disk; [onVerify] the bytes hashed. */
    suspend fun run(onProgress: (Long) -> Unit, onVerify: (Long) -> Unit, onRetry: (String) -> Unit) = withContext(Dispatchers.IO) {
        files.directory.mkdirs()
        if (files.findExisting(onVerify)) return@withContext
        val spec = files.spec
        if (files.partialBytes() > spec.sizeBytes) files.discardPartial()
        var failures = 0
        while (files.partialBytes() < spec.sizeBytes) {
            ensureActive()
            val missing = spec.sizeBytes - files.partialBytes()
            if (usableSpace() < missing + SPARE_BYTES) {
                throw DownloadException("Luna needs ${gb(missing + SPARE_BYTES)} of free space; this phone has ${gb(usableSpace())}.")
            }
            awaitNetwork()
            val before = files.partialBytes()
            try {
                fetch(before, onProgress)
                failures = 0
            } catch (e: DownloadException) {
                throw e
            } catch (e: IOException) {
                ensureActive()
                failures = if (files.partialBytes() > before) 0 else failures + 1
                if (failures >= MAX_FAILURES) throw IOException("The download keeps failing (${e.message ?: e.javaClass.simpleName}). What arrived is kept; tap Resume to continue.")
                onRetry(e.message ?: "Connection lost")
                delay(retryDelayMillis(failures))
            }
        }
        files.finish(onVerify)
    }

    private suspend fun fetch(from: Long, onProgress: (Long) -> Unit) = coroutineScope {
        val connection = URL(files.spec.url).openConnection() as HttpURLConnection
        val closer = disconnectOnCancel(connection)
        try {
            connection.connectTimeout = 20_000
            connection.readTimeout = 30_000
            connection.setRequestProperty("User-Agent", "Luna-Android")
            connection.setRequestProperty("Accept-Encoding", "identity")
            if (from > 0) connection.setRequestProperty("Range", "bytes=$from-")
            val append = when (val status = connection.responseCode) {
                206 -> {
                    val range = connection.getHeaderField("Content-Range").orEmpty()
                    if (!range.startsWith("bytes $from-") || !range.endsWith("/${files.spec.sizeBytes}")) throw DownloadException("The server offered a different file. Nothing was changed.")
                    true
                }
                200 -> {
                    // No range support: the whole file comes again, so only accept it when it starts at zero.
                    if (connection.contentLengthLong != files.spec.sizeBytes) throw DownloadException("The server offered a different file. Nothing was changed.")
                    if (from > 0) throw IOException("the server did not resume")
                    false
                }
                401, 403, 404, 410 -> throw DownloadException("The model is not available at its download link (HTTP $status).")
                else -> throw IOException("HTTP $status")
            }
            var total = if (append) from else 0
            connection.inputStream.use { input ->
                FileOutputStream(files.partial, append).use { out ->
                    val buffer = ByteArray(1 shl 18)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        if (!networkAllowed()) return@coroutineScope
                        val n = input.read(buffer)
                        if (n < 0) break
                        if (total + n > files.spec.sizeBytes) throw DownloadException("The server sent more than the model file. Try again later.")
                        out.write(buffer, 0, n)
                        total += n
                        onProgress(total)
                    }
                    out.fd.sync()
                }
            }
            if (total < files.spec.sizeBytes) throw IOException("the connection closed early")
        } finally {
            closer.cancel()
            connection.disconnect()
        }
    }

    companion object {
        const val SPARE_BYTES = 500_000_000L
        private const val MAX_FAILURES = 6
        internal fun gb(bytes: Long) = "%.1f GB".format(java.util.Locale.ROOT, bytes / 1e9)
    }
}
