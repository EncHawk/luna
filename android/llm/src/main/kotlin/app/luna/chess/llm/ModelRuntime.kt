package app.luna.chess.llm

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

// STUB until A7: the narrator pipeline in :coach owns ModelRuntime, ChatMessage and GenerationOptions
// (SPEC-ANDROID.md section 1: ":llm imports :core and :coach for ModelRuntime and ChatMessage").
// These mirror the desktop server/narrator/client.ts shapes one to one; when A7 lands, delete this file,
// depend on :coach and keep LlamaRuntime unchanged apart from the imports.

/** Desktop `ChatMessage.role`. [wire] is the template role name. */
enum class ChatRole(val wire: String) { SYSTEM("system"), USER("user"), ASSISTANT("assistant") }

/** Desktop `ChatMessage { role, content }`. */
data class ChatMessage(val role: ChatRole, val content: String)

/** Desktop `GenerationOptions { maxTokens, temperature, onUsage? }`. [seed] is ours: fixed for tests and benches. */
data class GenerationOptions(
    val maxTokens: Int,
    val temperature: Double,
    val onUsage: ((Int) -> Unit)? = null,
    val seed: Int = DEFAULT_SEED,
) {
    companion object {
        const val DEFAULT_SEED = 0x1A7A
    }
}

/** Desktop `ModelRuntime.state` strings. */
enum class RuntimeState(val wire: String) {
    IDLE("idle"),
    LOADING_MODEL("loading_model"),
    READY("ready"),

    /** Sticky for this session (load failure, two generation errors, no dotprod) until [ModelRuntime.reconfigure]. */
    TEMPLATE("template"),
}

/**
 * Thrown by [ModelRuntime.ensureReady] and [ModelRuntime.generate] when the request must use template mode.
 * The narrator catches it and reports `status: template` with [reason] (SPEC-ANDROID.md 2.4, template fallback).
 */
class TemplateFallbackException(val reason: GateReason, message: String) : Exception(message)

/**
 * Desktop `ModelRuntime`. Cancellation replaces the desktop AbortSignal: cancelling the collecting coroutine
 * of [generate] stops native generation within one token, and cancelling [ensureReady] abandons the wait
 * (a load already running finishes and is kept, as the desktop shares one cold start between callers).
 */
interface ModelRuntime {
    val state: StateFlow<RuntimeState>
    val modelHash: String
    val loadMs: Long
    val peakMemoryBytes: Long?
    val error: String?

    suspend fun ensureReady()

    /** Streams complete UTF-8 text pieces. Throws [TemplateFallbackException] when the model cannot be used. */
    fun generate(messages: List<ChatMessage>, options: GenerationOptions): Flow<String>

    /** Unloads the model now; the next request loads it again. */
    suspend fun stop()

    suspend fun reconfigure(modelPath: String, modelHash: String) {}
}
