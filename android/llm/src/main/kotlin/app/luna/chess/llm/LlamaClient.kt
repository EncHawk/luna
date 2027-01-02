package app.luna.chess.llm

import app.luna.chess.coach.luna.ChatMessage
import app.luna.chess.coach.luna.ChatReply
import app.luna.chess.coach.luna.GenerationOptions
import app.luna.chess.coach.luna.ToolCall
import app.luna.chess.data.json.Json
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import java.io.BufferedReader
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** The server is there but not up yet (503): nothing was generated, and asking again once it is awake will work. */
class ServerAsleep : IOException("Luna is still waking up")

/** Streams `/v1/chat/completions` from a llama-server. Cancelling the caller closes the connection, which stops generation. */
class LlamaClient(private val baseUrl: String, private val apiKey: String, private val connectMillis: Int = 5_000) {
    suspend fun chat(messages: List<ChatMessage>, options: GenerationOptions, onToken: suspend (String) -> Unit): ChatReply = coroutineScope {
        val connection = URL("$baseUrl/v1/chat/completions").openConnection() as HttpURLConnection
        val closer = disconnectOnCancel(connection)
        val pieces = Channel<String>(Channel.UNLIMITED)
        val stream = StreamReader()
        // Reading blocks a thread; tokens reach the caller on its own context.
        val reading = launch(Dispatchers.IO) {
            try {
                connection.requestMethod = "POST"
                connection.doOutput = true
                connection.connectTimeout = connectMillis
                // The first token waits for the whole prompt, which takes a while on a phone.
                connection.readTimeout = 180_000
                connection.setRequestProperty("Content-Type", "application/json")
                connection.setRequestProperty("Authorization", "Bearer $apiKey")
                connection.outputStream.use { it.write(Json.write(request(messages, options)).toByteArray()) }
                if (connection.responseCode == 503) throw ServerAsleep()
                if (connection.responseCode != 200) throw IOException(errorMessage(connection))
                connection.inputStream.bufferedReader().use { stream.read(it) { piece -> pieces.trySend(piece) } }
            } catch (e: ServerAsleep) {
                throw e
            } catch (e: IOException) {
                ensureActive() // a cancelled request fails with a closed socket: report the cancellation instead
                throw IOException("Luna stopped answering: ${e.message}", e)
            } finally {
                pieces.close()
                connection.disconnect()
            }
        }
        try {
            for (piece in pieces) onToken(piece)
            reading.join()
        } finally {
            closer.cancel()
            if (reading.isActive) connection.disconnect()
        }
        stream.reply()
    }

    private fun errorMessage(c: HttpURLConnection): String {
        val body = runCatching { c.errorStream?.bufferedReader()?.use { it.readText() } }.getOrNull().orEmpty()
        val message = ((Json.parseOrNull(body) as? Map<*, *>)?.get("error") as? Map<*, *>)?.get("message") as? String
        return message ?: "HTTP ${c.responseCode}"
    }

    /** Assembles the server-sent events: text pieces, and tool calls whose name and arguments arrive in parts. */
    internal class StreamReader {
        private val text = StringBuilder()
        private class Call(var name: String = "", val arguments: StringBuilder = StringBuilder())
        private val calls = sortedMapOf<Int, Call>()

        fun read(reader: BufferedReader, onText: (String) -> Unit) {
            var finished = false
            while (true) {
                val line = reader.readLine() ?: break
                if (!line.startsWith("data:")) continue
                val data = line.substring(5).trim()
                if (data == "[DONE]") return
                val event = Json.parse(data) as? Map<*, *> ?: continue
                (event["error"] as? Map<*, *>)?.let { throw IOException(it["message"] as? String ?: "generation failed") }
                val choice = (event["choices"] as? List<*>)?.firstOrNull() as? Map<*, *> ?: continue
                if (choice["finish_reason"] != null) finished = true
                val delta = choice["delta"] as? Map<*, *> ?: continue
                (delta["content"] as? String)?.takeIf { it.isNotEmpty() }?.let { text.append(it); onText(it) }
                for (item in delta["tool_calls"] as? List<*> ?: continue) {
                    val part = item as? Map<*, *> ?: continue
                    val call = calls.getOrPut((part["index"] as? Number)?.toInt() ?: 0) { Call() }
                    val function = part["function"] as? Map<*, *> ?: continue
                    (function["name"] as? String)?.let { call.name += it }
                    (function["arguments"] as? String)?.let { call.arguments.append(it) }
                }
            }
            if (!finished) throw IOException("the answer was cut off")
        }

        @Suppress("UNCHECKED_CAST")
        fun reply() = ChatReply(text.toString(), calls.values.map { ToolCall(it.name, Json.parseOrNull(it.arguments.toString()) as? Map<String, Any?> ?: emptyMap()) })
    }

    companion object {
        internal fun request(messages: List<ChatMessage>, options: GenerationOptions): Map<String, Any?> {
            var nextId = 0
            val open = ArrayDeque<String>()
            return buildMap {
                put("messages", messages.map { m ->
                    buildMap {
                        put("role", m.role)
                        put("content", m.content)
                        if (m.toolCalls.isNotEmpty()) put("tool_calls", m.toolCalls.map { call ->
                            val id = "call_${nextId++}".also(open::addLast)
                            mapOf("id" to id, "type" to "function", "function" to mapOf("name" to call.name, "arguments" to Json.write(call.arguments)))
                        })
                        if (m.role == "tool") { put("tool_call_id", open.removeFirstOrNull() ?: "call"); put("name", m.toolName) }
                    }
                })
                put("stream", true)
                put("max_tokens", options.maxTokens)
                put("temperature", options.temperature)
                put("top_p", 0.95)
                put("top_k", 40)
                put("cache_prompt", true)
                put("chat_template_kwargs", mapOf("enable_thinking" to false))
                if (options.tools.isNotEmpty()) put("tools", options.tools)
            }
        }
    }
}
