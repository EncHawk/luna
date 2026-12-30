package app.luna.chess.services.cloud

import app.luna.chess.coach.luna.ChatMessage
import app.luna.chess.coach.luna.ChatReply
import app.luna.chess.coach.luna.GenerationOptions
import app.luna.chess.coach.luna.LunaRuntime
import app.luna.chess.core.LunaState
import app.luna.chess.core.LunaStatus
import app.luna.chess.llm.LlamaClient
import app.luna.chess.llm.ServerAsleep
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Luna in the cloud: the same model behind the same llama-server interface as on the phone, on a graphics card. */
class CloudLuna(private val server: CloudServer, private val client: LlamaClient, override val modelName: String) : LunaRuntime {
    private val lock = Mutex()
    private val _status = MutableStateFlow(LunaStatus())
    val status: StateFlow<LunaStatus> = _status.asStateFlow()
    @Volatile private var heardAt: Long? = null

    /** The server goes to sleep three minutes after the last question (scaledown_window in cloud/luna_cloud.py). */
    override val ready: Boolean get() = heardAt?.let { System.nanoTime() - it < AWAKE_NANOS } == true

    override suspend fun ensureReady() = lock.withLock {
        if (ready) return@withLock
        _status.value = LunaStatus(LunaState.LOADING)
        try {
            server.awaken()
            heard()
        } catch (e: CancellationException) {
            _status.value = LunaStatus(LunaState.ASLEEP); throw e
        } catch (e: Exception) {
            _status.value = LunaStatus(LunaState.ERROR, e.message); throw e
        }
    }

    override suspend fun chat(messages: List<ChatMessage>, options: GenerationOptions, onToken: suspend (String) -> Unit): ChatReply {
        val reply = try {
            client.chat(messages, options, onToken)
        } catch (_: ServerAsleep) {
            heardAt = null
            ensureReady()
            client.chat(messages, options, onToken)
        }
        heard()
        return reply
    }

    private fun heard() { heardAt = System.nanoTime(); _status.value = LunaStatus(LunaState.READY) }

    private companion object { const val AWAKE_NANOS = 150L * 1_000_000_000 }
}
