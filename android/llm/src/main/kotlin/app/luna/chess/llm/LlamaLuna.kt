package app.luna.chess.llm

import app.luna.chess.coach.luna.ChatMessage
import app.luna.chess.coach.luna.ChatReply
import app.luna.chess.coach.luna.GenerationOptions
import app.luna.chess.coach.luna.LunaRuntime
import app.luna.chess.core.LunaState
import app.luna.chess.core.LunaStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Luna on this phone: starts llama-server for the first question, keeps it while the player talks, and stops it
 * after [idleMillis] without a question or when Android asks for memory.
 */
class LlamaLuna(
    private val scope: CoroutineScope,
    override val modelName: String,
    /** Null when Luna may load, else why not. Asked before every start. */
    private val refusal: suspend () -> String?,
    private val config: () -> ServerConfig,
    private val idleMillis: () -> Long,
) : LunaRuntime {
    private val lock = Mutex()
    private var server: LlamaServer? = null
    private var idle: Job? = null
    @Volatile private var active = 0
    private val _status = MutableStateFlow(LunaStatus())
    val status: StateFlow<LunaStatus> = _status.asStateFlow()

    override val ready: Boolean get() = server?.alive == true

    override suspend fun ensureReady() { running() }

    private suspend fun running(): LlamaServer = lock.withLock {
        server?.takeIf { it.alive }?.let { return it }
        server = null
        refusal()?.let {
            set(LunaState.UNAVAILABLE, it)
            throw IllegalStateException(it)
        }
        set(LunaState.LOADING)
        try {
            LlamaServer.start(config()).also { server = it; set(LunaState.READY); scheduleUnload() }
        } catch (e: CancellationException) {
            set(LunaState.ASLEEP); throw e
        } catch (e: Exception) {
            set(LunaState.ERROR, e.message); throw e
        }
    }

    override suspend fun chat(messages: List<ChatMessage>, options: GenerationOptions, onToken: suspend (String) -> Unit): ChatReply {
        val running = running()
        idle?.cancel()
        active++
        try {
            return LlamaClient(running.baseUrl, running.apiKey).chat(messages, options, onToken)
        } finally {
            active--
            if (!running.alive) set(LunaState.ERROR, "Luna was stopped by the phone, probably to free memory. Ask again to wake it.")
            scheduleUnload()
        }
    }

    private fun scheduleUnload() {
        idle?.cancel()
        idle = scope.launch { delay(idleMillis()); unload() }
    }

    /** Frees the model's memory. A question in progress keeps it. */
    suspend fun unload() {
        if (active > 0) return
        lock.withLock {
            server?.stop() ?: return
            server = null
            set(LunaState.ASLEEP)
        }
    }

    private fun set(state: LunaState, reason: String? = null) { _status.value = LunaStatus(state, reason) }
}
