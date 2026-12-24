package app.luna.chess.llm

/** Receives each generated token's UTF-8 bytes (may end mid-character). Called on the LLM thread. */
fun interface TokenSink {
    fun onToken(bytes: ByteArray)
}

/** Sampling for one request. Defaults are llama-server's, which the desktop narrator uses unchanged. */
data class SamplingParams(
    val temperature: Float,
    val seed: Int,
    val topP: Float = 0.95f,
    val topK: Int = 40,
    val minP: Float = 0.05f,
)

/** Result of one native generation (luna_llm.cpp nativeGenerate). */
data class NativeGenStats(
    val status: Int,
    val promptTokens: Int,
    val generatedTokens: Int,
    val promptUs: Long,
    val firstTokenUs: Long,
    val decodeUs: Long,
    val totalUs: Long,
) {
    /** Decode speed after the first token (the usual tg tok/s). */
    val tokensPerSecond: Double
        get() = if (generatedTokens > 1 && decodeUs > 0) (generatedTokens - 1) * 1e6 / decodeUs else 0.0

    companion object {
        const val EOG = 0
        const val MAX_TOKENS = 1
        const val CANCELLED = 2
        const val CONTEXT_FULL = 3
        const val DECODE_ERROR = -1
        const val CALLBACK_ERROR = -2

        fun of(v: LongArray) = NativeGenStats(v[0].toInt(), v[1].toInt(), v[2].toInt(), v[3], v[4], v[5], v[6])
    }
}

/**
 * The native operations LlamaRuntime needs, as an interface so the runtime's lifecycle, prefix cache,
 * cancellation and UTF-8 handling are tested on the host with a fake. [JniLlm] is the real one.
 * Handles are opaque native pointers; 0 means none.
 */
interface NativeLlm {
    fun load(path: String, nCtx: Int, nThreads: Int, nBatch: Int): Long
    fun unload(handle: Long)
    fun tokenize(handle: Long, text: String): IntArray
    fun clear(handle: Long)
    /** Clears the sequence and evaluates [tokens]; returns a [NativeGenStats] status code. */
    fun evalPrefix(handle: Long, tokens: IntArray, cancel: Long): Int
    fun stateSave(handle: Long): Long
    fun stateRestore(handle: Long, blob: Long): Boolean
    fun stateSize(blob: Long): Long
    fun stateFree(blob: Long)
    fun cancelNew(): Long
    fun cancelSet(flag: Long)
    fun cancelFree(flag: Long)
    fun generate(handle: Long, tokens: IntArray, maxTokens: Int, sampling: SamplingParams, cancel: Long, sink: TokenSink): NativeGenStats
    /** [VmRSS kB, VmHWM kB]. */
    fun memoryUsageKb(): LongArray
    fun resetPeakRss(): Boolean
    /** [model bytes, parameters, n_ctx, n_ctx_train]. */
    fun modelInfo(handle: Long): LongArray
    fun systemInfo(): String
}

/** JNI entry points in libluna_llm.so. Load the library only through [JniLlm.loadLibrary]. */
object LlamaNative {
    @JvmStatic external fun nativeSetVerbose(verbose: Boolean)
    @JvmStatic external fun nativeSystemInfo(): String
    @JvmStatic external fun nativeLoad(path: ByteArray, nCtx: Int, nThreads: Int, nBatch: Int): Long
    @JvmStatic external fun nativeUnload(handle: Long)
    @JvmStatic external fun nativeModelInfo(handle: Long): LongArray
    @JvmStatic external fun nativeTokenize(handle: Long, text: ByteArray, addSpecial: Boolean, parseSpecial: Boolean): IntArray
    @JvmStatic external fun nativeClear(handle: Long)
    @JvmStatic external fun nativeEvalPrefix(handle: Long, tokens: IntArray, cancel: Long): Long
    @JvmStatic external fun nativeStateSave(handle: Long): Long
    @JvmStatic external fun nativeStateRestore(handle: Long, blob: Long): Boolean
    @JvmStatic external fun nativeStateSize(blob: Long): Long
    @JvmStatic external fun nativeStateFree(blob: Long)
    @JvmStatic external fun nativeCancelNew(): Long
    @JvmStatic external fun nativeCancelSet(flag: Long)
    @JvmStatic external fun nativeCancelFree(flag: Long)
    @JvmStatic external fun nativeGenerate(
        handle: Long, tokens: IntArray, maxTokens: Int, temperature: Float, topP: Float, topK: Int, minP: Float,
        seed: Int, cancel: Long, sink: TokenSink,
    ): LongArray
    @JvmStatic external fun nativeMemoryUsage(): LongArray
    @JvmStatic external fun nativeResetPeakRss(): Boolean
}

object JniLlm : NativeLlm {
    @Volatile private var loaded = false

    /**
     * Loads libluna_llm.so. Call only after the gate confirmed `asimddp` (spec 2.4 rule 3: the library may
     * contain dotprod instructions anywhere, including static initialisers). Returns false if loading fails.
     */
    @Synchronized
    fun loadLibrary(): Boolean {
        if (loaded) return true
        loaded = try {
            System.loadLibrary("luna_llm")
            true
        } catch (_: UnsatisfiedLinkError) {
            false
        }
        return loaded
    }

    override fun load(path: String, nCtx: Int, nThreads: Int, nBatch: Int): Long {
        check(loadLibrary()) { "libluna_llm.so could not be loaded" }
        return LlamaNative.nativeLoad(path.toByteArray(Charsets.UTF_8), nCtx, nThreads, nBatch)
    }
    override fun unload(handle: Long) = LlamaNative.nativeUnload(handle)
    override fun tokenize(handle: Long, text: String): IntArray =
        LlamaNative.nativeTokenize(handle, text.toByteArray(Charsets.UTF_8), false, true)
    override fun clear(handle: Long) = LlamaNative.nativeClear(handle)
    override fun evalPrefix(handle: Long, tokens: IntArray, cancel: Long): Int =
        LlamaNative.nativeEvalPrefix(handle, tokens, cancel).toInt()
    override fun stateSave(handle: Long): Long = LlamaNative.nativeStateSave(handle)
    override fun stateRestore(handle: Long, blob: Long): Boolean = LlamaNative.nativeStateRestore(handle, blob)
    override fun stateSize(blob: Long): Long = LlamaNative.nativeStateSize(blob)
    override fun stateFree(blob: Long) = LlamaNative.nativeStateFree(blob)
    override fun cancelNew(): Long { check(loadLibrary()); return LlamaNative.nativeCancelNew() }
    override fun cancelSet(flag: Long) = LlamaNative.nativeCancelSet(flag)
    override fun cancelFree(flag: Long) = LlamaNative.nativeCancelFree(flag)
    override fun generate(handle: Long, tokens: IntArray, maxTokens: Int, sampling: SamplingParams, cancel: Long, sink: TokenSink) =
        NativeGenStats.of(
            LlamaNative.nativeGenerate(
                handle, tokens, maxTokens, sampling.temperature, sampling.topP, sampling.topK, sampling.minP,
                sampling.seed, cancel, sink,
            ),
        )
    override fun memoryUsageKb(): LongArray = if (loadLibrary()) LlamaNative.nativeMemoryUsage() else longArrayOf(-1, -1)
    override fun resetPeakRss(): Boolean = loadLibrary() && LlamaNative.nativeResetPeakRss()
    override fun modelInfo(handle: Long): LongArray = LlamaNative.nativeModelInfo(handle)
    override fun systemInfo(): String = if (loadLibrary()) LlamaNative.nativeSystemInfo() else "libluna_llm.so not loaded"
}
