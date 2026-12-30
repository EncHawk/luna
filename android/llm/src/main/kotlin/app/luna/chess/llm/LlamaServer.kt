package app.luna.chess.llm

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URL
import java.security.SecureRandom
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

data class ServerConfig(
    val executable: File,
    val model: File,
    /** Private, writable folder: llama.cpp wants a home and cache directory, which apps do not have. */
    val home: File,
    val threads: Int,
    val contextTokens: Int = 8192,
    val repack: Boolean = true,
    val extraArgs: List<String> = emptyList(),
    val startTimeoutMillis: Long = 180_000,
)

/**
 * One llama-server child process. It listens on 127.0.0.1 only, on a free port, behind a random key, because
 * other apps on the phone can reach local ports too.
 */
class LlamaServer private constructor(private val process: Process, val baseUrl: String, val apiKey: String, private val log: ArrayDeque<String>) {
    val alive: Boolean get() = process.isAlive

    fun lastLog(lines: Int = 5): String = synchronized(log) { log.takeLast(lines).joinToString("\n") }

    suspend fun stop() = withContext(Dispatchers.IO) { kill() }

    fun kill() {
        process.destroy()
        if (!process.waitFor(2, TimeUnit.SECONDS)) process.destroyForcibly()
    }

    private suspend fun awaitReady(timeoutMillis: Long) {
        val deadline = System.nanoTime() + timeoutMillis * 1_000_000
        while (true) {
            if (!process.isAlive) throw IOException("Luna could not start (exit ${process.exitValue()}): ${lastLog(3)}")
            if (healthy()) return
            if (System.nanoTime() > deadline) throw IOException("Luna took too long to wake up")
            delay(200)
        }
    }

    private suspend fun healthy(): Boolean = runInterruptible(Dispatchers.IO) {
        val c = URL("$baseUrl/health").openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 1_000
            c.readTimeout = 2_000
            c.responseCode == 200
        } catch (_: IOException) {
            false
        } finally {
            c.disconnect()
        }
    }

    companion object {
        fun command(config: ServerConfig, port: Int): List<String> = listOf(
            config.executable.path, "--model", config.model.path, "--host", "127.0.0.1", "--port", "$port",
            "--ctx-size", "${config.contextTokens}", "--parallel", "1",
            "--threads", "${config.threads}", "--threads-batch", "${config.threads}",
            // The template inside the model file is the format Luna was trained on; it never thinks aloud.
            "--jinja", "--reasoning-budget", "0",
            // Desktop defaults keep gigabytes of old prompts in memory.
            "--cache-ram", "0", "--ctx-checkpoints", "3",
            "--fit", "off", "--offline", "--no-slots", if (config.repack) "--repack" else "--no-repack",
        ) + config.extraArgs

        /** Starts the process and waits until the model is loaded. Cancelling stops the process again. */
        suspend fun start(config: ServerConfig): LlamaServer = withContext(Dispatchers.IO) {
            if (!config.executable.isFile) throw IOException("llama-server is missing from this build")
            config.home.mkdirs()
            val port = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }
            val key = ByteArray(16).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
            val process = ProcessBuilder(command(config, port)).directory(config.home).redirectErrorStream(true).apply {
                environment()["HOME"] = config.home.path
                environment()["LLAMA_CACHE"] = config.home.path
                environment()["LLAMA_API_KEY"] = key
            }.start()
            process.outputStream.close()
            val log = ArrayDeque<String>()
            // The pipe must be drained or the server blocks once it fills.
            thread(isDaemon = true, name = "llama-server-log") {
                runCatching {
                    process.inputStream.bufferedReader().forEachLine { line ->
                        synchronized(log) { log.addLast(line); if (log.size > 60) log.removeFirst() }
                    }
                }
            }
            val server = LlamaServer(process, "http://127.0.0.1:$port", key, log)
            try {
                server.awaitReady(config.startTimeoutMillis)
                server
            } catch (e: CancellationException) {
                server.kill(); throw e
            } catch (e: IOException) {
                server.kill(); throw e
            }
        }
    }
}
