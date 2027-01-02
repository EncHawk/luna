package app.luna.chess.services.cloud

import app.luna.chess.BuildConfig
import app.luna.chess.data.json.Json
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException

/** Luna's servers on Modal (cloud/luna_cloud.py). A build that has them sends reviews, analysis and questions there; see [CloudGate] for what happens offline. */
data class CloudConfig(val engineUrl: String, val lunaUrl: String, val token: String) {
    companion object {
        /** From android/local.properties at build time; null for a build that runs everything on the phone. Tests always do. */
        fun ofThisBuild(): CloudConfig? =
            if (BuildConfig.CLOUD_TOKEN.isEmpty() || System.getProperty("luna.cloud") == "off") null
            else CloudConfig(BuildConfig.CLOUD_ENGINE_URL, BuildConfig.CLOUD_LUNA_URL, BuildConfig.CLOUD_TOKEN)
    }
}

/** Trying again now would not help. */
class CloudRefusal(message: String) : IOException(message)

/**
 * One server in the cloud. It sleeps when nobody uses it, and answers 503 while it wakes up (seconds for Stockfish,
 * longer for Luna), so every request waits for that. Closing a connection stops the work behind it.
 */
class CloudServer(private val baseUrl: String, private val token: String, private val io: CoroutineDispatcher, private val wakeMillis: Long = 300_000, private val pollMillis: Long = 1_000) {

    /** Wakes the server and returns once it can answer. */
    suspend fun awaken() = request("/health", null).collect {}

    /** Posts [body] as JSON and streams the answer line by line. */
    fun post(path: String, body: Any?): Flow<String> = request(path, Json.write(body).toByteArray())

    /** The end of a connection, sent after its lines: a failing channel would drop those not collected yet. */
    private class Failure(val cause: IOException)

    private fun request(path: String, body: ByteArray?): Flow<String> = channelFlow<Any> {
        val deadline = System.nanoTime() + wakeMillis * 1_000_000
        while (true) {
            val connection = URL(baseUrl + path).openConnection() as HttpURLConnection
            // A blocked read ends only when its connection closes.
            val closer = launch(start = CoroutineStart.UNDISPATCHED) { try { awaitCancellation() } finally { connection.disconnect() } }
            try {
                if (open(connection, body)) {
                    connection.inputStream.bufferedReader().use { reader -> while (true) send(reader.readLine() ?: break) }
                    return@channelFlow
                }
            } catch (e: IOException) {
                ensureActive() // a cancelled request fails with a closed socket: report the cancellation instead
                send(Failure(if (e is CloudRefusal) e else IOException(explain(e), e)))
                return@channelFlow
            } finally {
                closer.cancel()
            }
            if (System.nanoTime() > deadline) { send(Failure(CloudRefusal("Luna's cloud is taking too long to wake up. Try again in a minute."))); return@channelFlow }
            delay(pollMillis)
        }
    }.buffer(Channel.UNLIMITED).flowOn(io).map { if (it is Failure) throw it.cause else it as String }

    /** False while the server is asleep or full. */
    private fun open(c: HttpURLConnection, body: ByteArray?): Boolean {
        c.connectTimeout = 15_000
        // The engine sends a sign of life every ten seconds.
        c.readTimeout = 45_000
        c.setRequestProperty("Authorization", "Bearer $token")
        c.setRequestProperty("User-Agent", "Luna-Android")
        if (body != null) {
            c.requestMethod = "POST"
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json")
            c.outputStream.use { it.write(body) }
        }
        return when (val code = c.responseCode) {
            200 -> true
            429, 502, 503, 504 -> false
            401, 403 -> throw CloudRefusal("Luna's cloud no longer accepts this version of the app. Please update Knightly.")
            else -> throw CloudRefusal("Luna's cloud answered with an error ($code)")
        }
    }

    private fun explain(e: IOException) = when (e) {
        is UnknownHostException -> "No internet connection. Luna needs it."
        is SocketTimeoutException -> "Luna's cloud did not answer in time. Try again."
        else -> "The connection to Luna's cloud was lost. Try again."
    }
}
