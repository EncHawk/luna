package app.luna.chess.llm

import java.io.Closeable
import java.util.concurrent.Executors
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Runtime settings. Phone defaults from SPEC-ANDROID.md 2.4; [nThreads] comes from [DeviceProbe]. */
data class LlamaConfig(
    val modelPath: String,
    val modelHash: String = "unavailable",
    /** 4096 tokens: the system prompt, two worked examples, a brief and a 150-word answer fit with room. */
    val nCtx: Int = 4096,
    val nThreads: Int = 4,
    val nBatch: Int = 512,
    /** NARRATOR_IDLE_MINUTES = 10 on phones. */
    val idleUnloadMs: Long = 10 * 60_000L,
    /** Desktop explain.ts timeout, kept here as a backstop. */
    val generationTimeoutMs: Long = 45_000L,
    /** Desktop client.ts cap ("Narrator output too large"). */
    val maxOutputChars: Int = 64_000,
    val prefixCache: Boolean = true,
    /** One entry per narrator level. */
    val prefixCacheSize: Int = 3,
)

/** Details of the last generation, for the benchmark and Diagnostics. Times in milliseconds. */
data class GenerationReport(
    val prefixHit: Boolean,
    /** Prefix was evaluated in this request (cold level) or the whole prompt was (cache off or unusable). */
    val prefixTokens: Int,
    val prefixEvalMs: Double,
    /** From the generate() call to the first emitted text, excluding any model load. */
    val ttftMs: Double,
    val native: NativeGenStats,
    val textChars: Int,
    /** Tokens the native loop produced after the cancel flag was set (acceptance: at most 1). -1 if not cancelled. */
    val tokensAfterCancel: Int = -1,
)

/**
 * llama.cpp narrator runtime over JNI (A8; spec 2.4). Implements the desktop ModelRuntime contract:
 *
 * - **Lazy load / unload.** The model loads on the first request (state `loading_model`) and unloads after
 *   [LlamaConfig.idleUnloadMs], on [stop] (onTrimMemory, app to background) and on a sticky fallback.
 * - **Gate.** Every request first runs [LlmGate] on fresh [GateInputs]; a failure throws
 *   [TemplateFallbackException] so the narrator answers in template mode.
 * - **Streaming.** [generate] is a callbackFlow fed by the native token callback through [Utf8Assembler].
 * - **Cancel.** Cancelling the collector sets a native atomic flag that is checked before every decode and
 *   inside llama_decode (abort callback), so generation stops within one token.
 * - **Prefix cache.** The rendered prompt is split before the last user turn; the prefix's evaluated state is
 *   cached per prefix text (three levels) and restored before each brief.
 *
 * All native calls run on one dedicated thread ([dispatcher]), which also serialises concurrent requests.
 */
class LlamaRuntime(
    config: LlamaConfig,
    private val native: NativeLlm = JniLlm,
    /** Current device and model facts; the runtime adds its own load-failure and error counts. */
    private val gateInputs: () -> GateInputs,
    dispatcher: CoroutineDispatcher? = null,
    private val nanoTime: () -> Long = System::nanoTime,
) : ModelRuntime, Closeable {

    private val ownedDispatcher: ExecutorCoroutineDispatcher? = if (dispatcher == null) {
        Executors.newSingleThreadExecutor { r -> Thread(r, "luna-llm").apply { isDaemon = true } }
            .asCoroutineDispatcher()
    } else {
        null
    }
    private val llm: CoroutineDispatcher = dispatcher ?: ownedDispatcher!!
    private val scope = CoroutineScope(SupervisorJob() + llm)

    @Volatile var config: LlamaConfig = config
        private set

    private val _state = MutableStateFlow(RuntimeState.IDLE)
    override val state: StateFlow<RuntimeState> = _state.asStateFlow()
    private val _generating = MutableStateFlow(false)
    /** True while tokens stream; I3 drops background Stockfish to Threads 1 meanwhile (spec 2.4 "Threads"). */
    val generating: StateFlow<Boolean> = _generating.asStateFlow()

    override val modelHash: String get() = config.modelHash
    @Volatile override var loadMs: Long = 0
        private set
    /** Process VmHWM (the narrator runs in the app process until A8b). */
    @Volatile override var peakMemoryBytes: Long? = null
        private set
    @Volatile override var error: String? = null
        private set
    @Volatile var lastReport: GenerationReport? = null
        private set

    @Volatile private var loadFailed = false
    private val generationErrors = AtomicInteger(0)
    private val activeRequests = AtomicInteger(0)
    private val currentCancel = AtomicReference<CancelHandle?>(null)
    @Volatile private var idleJob: Job? = null
    @Volatile private var closed = false

    // LLM-thread-only state.
    private var handle = 0L
    private val cache = PrefixCache<Long>(config.prefixCacheSize) { native.stateFree(it) }
    private val verifiedSplits = HashSet<String>()
    private val unusablePrefixes = HashSet<String>()

    /** Runs the gate without loading anything (the narrator's mode resolver can call this up front). */
    fun gate(): GateDecision =
        LlmGate.decide(gateInputs().copy(loadFailed = loadFailed, generationErrors = generationErrors.get()))

    override suspend fun ensureReady() {
        checkGate()
        withContext(llm) { loadIfNeeded() }
        touch()
    }

    override fun generate(messages: List<ChatMessage>, options: GenerationOptions): Flow<String> = callbackFlow {
        checkGate()
        val requestStart = nanoTime()
        val cancel = CancelHandle(native)
        activeRequests.incrementAndGet()
        idleJob?.cancel()
        val timedOut = AtomicBoolean(false)
        val watchdog = launch {
            delay(config.generationTimeoutMs)
            timedOut.set(true)
            cancel.set()
        }
        val worker = launch(llm) {
            currentCancel.set(cancel)
            _generating.value = true
            try {
                runGeneration(messages, options, cancel, requestStart, timedOut) { trySend(it) }
            } finally {
                _generating.value = false
                currentCancel.compareAndSet(cancel, null)
            }
            channel.close()
        }
        // Runs after the native call has returned, or immediately if the worker never started.
        worker.invokeOnCompletion {
            watchdog.cancel()
            cancel.free()
            activeRequests.decrementAndGet()
            touch()
        }
        awaitClose { cancel.set() }
    }.buffer(Channel.UNLIMITED)

    override suspend fun stop() {
        currentCancel.get()?.set()
        idleJob?.cancel()
        withContext(NonCancellable + llm) { unloadNow() }
    }

    override suspend fun reconfigure(modelPath: String, modelHash: String) {
        stop()
        config = config.copy(modelPath = modelPath, modelHash = modelHash)
        loadFailed = false
        generationErrors.set(0)
        error = null
        loadMs = 0
        _state.value = RuntimeState.IDLE
    }

    /** [model bytes, parameters, n_ctx, n_ctx_train] of the loaded model; empty when nothing is loaded. */
    suspend fun modelInfo(): LongArray = withContext(llm) { if (handle != 0L) native.modelInfo(handle) else LongArray(0) }

    /** Unloads without waiting (ComponentCallbacks2.onTrimMemory, app moved to background). */
    fun stopAsync() {
        currentCancel.get()?.set()
        scope.launch { unloadNow() }
    }

    override fun close() {
        closed = true
        currentCancel.get()?.set()
        scope.launch { unloadNow() }.invokeOnCompletion {
            scope.cancel()
            ownedDispatcher?.close()
        }
    }

    // ---- internals -------------------------------------------------------------------------------------

    private fun checkGate() {
        check(!closed) { "Narrator runtime is closed" }
        val d = gate()
        val reason = d.reason ?: return
        if (reason.sticky) {
            _state.value = RuntimeState.TEMPLATE
            error = d.message
            scope.launch { unloadNow() }
        }
        throw TemplateFallbackException(reason, d.message)
    }

    /** LLM thread. */
    private fun loadIfNeeded(): Long {
        if (handle != 0L) return handle
        _state.value = RuntimeState.LOADING_MODEL
        val t0 = nanoTime()
        val h = try {
            native.load(config.modelPath, config.nCtx, config.nThreads, config.nBatch)
        } catch (e: Throwable) {
            if (e is Error && e !is UnsatisfiedLinkError) throw e
            0L
        }
        if (h == 0L) {
            loadFailed = true
            val msg = "The model failed to load. Using template mode for this session."
            error = msg
            _state.value = RuntimeState.TEMPLATE
            throw TemplateFallbackException(GateReason.LOAD_FAILED, msg)
        }
        handle = h
        loadMs = (nanoTime() - t0) / 1_000_000
        samplePeak()
        error = null
        _state.value = RuntimeState.READY
        return h
    }

    /** LLM thread. */
    private fun unloadNow() {
        cache.clear()
        verifiedSplits.clear()
        unusablePrefixes.clear()
        if (handle != 0L) {
            native.unload(handle)
            handle = 0L
        }
        if (_state.value != RuntimeState.TEMPLATE) _state.value = RuntimeState.IDLE
    }

    private fun touch() {
        idleJob?.cancel()
        if (closed || activeRequests.get() > 0) return
        idleJob = scope.launch {
            delay(config.idleUnloadMs)
            if (activeRequests.get() == 0) unloadNow()
        }
    }

    private fun samplePeak() {
        val hwmKb = native.memoryUsageKb().getOrElse(1) { -1L }
        if (hwmKb > 0) peakMemoryBytes = maxOf(peakMemoryBytes ?: 0L, hwmKb * 1024)
    }

    private fun countError(message: String) {
        if (generationErrors.incrementAndGet() >= LlmGate.MAX_GENERATION_ERRORS) {
            _state.value = RuntimeState.TEMPLATE
            error = "The model failed twice. Using template mode for this session. ($message)"
            unloadNow()
        }
    }

    private class Prompt(val tokens: IntArray, val prefixHit: Boolean, val prefixTokens: Int, val prefixEvalMs: Double)

    /** LLM thread. Returns null when cancelled during prefix evaluation. */
    private fun preparePrompt(h: Long, prefix: String, suffix: String, cancel: CancelHandle): Prompt? {
        fun whole(): Prompt {
            native.clear(h)
            return Prompt(native.tokenize(h, prefix + suffix), false, 0, 0.0)
        }
        if (!config.prefixCache) return whole()
        val key = PrefixCache.keyOf(prefix)
        if (key in unusablePrefixes) return whole()

        cache.get(key)?.let { blob ->
            if (native.stateRestore(h, blob)) return Prompt(native.tokenize(h, suffix), true, 0, 0.0)
            // b8855 could not restore this state (spec 2.4: fall back to re-evaluating, slower but correct).
            cache.remove(key)
            unusablePrefixes += key
            return whole()
        }

        val p = native.tokenize(h, prefix)
        val s = native.tokenize(h, suffix)
        if (key !in verifiedSplits) {
            if (!(p + s).contentEquals(native.tokenize(h, prefix + suffix))) {
                unusablePrefixes += key
                return whole()
            }
            verifiedSplits += key
        }
        val t0 = nanoTime()
        when (val st = native.evalPrefix(h, p, cancel.pointer)) {
            NativeGenStats.EOG -> Unit
            NativeGenStats.CANCELLED -> return null
            else -> {
                countError("prefix decode status $st")
                throw IllegalStateException("Narrator prefix evaluation failed ($st)")
            }
        }
        val evalMs = (nanoTime() - t0) / 1e6
        val blob = native.stateSave(h)
        if (blob != 0L) cache.put(key, blob) else unusablePrefixes += key
        return Prompt(s, false, p.size, evalMs)
    }

    /** LLM thread. Blocks until generation ends; [emit] must not block. */
    private fun runGeneration(
        messages: List<ChatMessage>,
        options: GenerationOptions,
        cancel: CancelHandle,
        requestStart: Long,
        timedOut: AtomicBoolean,
        emit: (String) -> Unit,
    ) {
        val loadedHere = handle == 0L
        val h = loadIfNeeded()
        if (cancel.isSet) return
        val (prefix, suffix) = ChatFormatter.split(messages)
        val readyAt = nanoTime()
        val prompt = preparePrompt(h, prefix, suffix, cancel) ?: return

        val assembler = Utf8Assembler()
        var chars = 0
        var overflow = false
        var firstAt = 0L
        val sink = TokenSink { bytes ->
            if (overflow) return@TokenSink
            cancel.tokens.incrementAndGet()
            val text = assembler.push(bytes)
            if (text.isEmpty()) return@TokenSink
            if (firstAt == 0L) firstAt = nanoTime()
            chars += text.length
            if (chars > config.maxOutputChars) {
                overflow = true
                cancel.set()
            } else {
                emit(text)
            }
        }
        val sampling = SamplingParams(temperature = options.temperature.toFloat(), seed = options.seed)
        val stats = native.generate(h, prompt.tokens, options.maxTokens, sampling, cancel.pointer, sink)
        val tail = assembler.flush()
        if (tail.isNotEmpty() && !overflow) {
            if (firstAt == 0L) firstAt = nanoTime()
            chars += tail.length
            emit(tail)
        }
        samplePeak()
        options.onUsage?.invoke(stats.generatedTokens)
        // A request that had to load the model measures TTFT from the moment the model was ready.
        val ttftFrom = if (loadedHere) readyAt else requestStart
        lastReport = GenerationReport(
            prefixHit = prompt.prefixHit,
            prefixTokens = prompt.prefixTokens,
            prefixEvalMs = prompt.prefixEvalMs,
            ttftMs = if (firstAt == 0L) 0.0 else (firstAt - ttftFrom) / 1e6,
            native = stats,
            textChars = chars,
            tokensAfterCancel = if (cancel.isSet) stats.generatedTokens - cancel.tokensAtSet else -1,
        )
        when (stats.status) {
            NativeGenStats.EOG, NativeGenStats.MAX_TOKENS, NativeGenStats.CONTEXT_FULL -> Unit
            NativeGenStats.CANCELLED -> when {
                overflow -> throw IllegalStateException("Narrator output too large")
                timedOut.get() -> {
                    countError("timeout")
                    throw TimeoutException("Generation exceeded ${config.generationTimeoutMs / 1000} seconds")
                }
                else -> Unit // the collector cancelled
            }
            else -> {
                countError("decode status ${stats.status}")
                throw IllegalStateException("Narrator generation failed (${stats.status})")
            }
        }
    }

    /** A native cancel flag that is safe to set from any thread at any time, and freed exactly once. */
    private class CancelHandle(private val native: NativeLlm) {
        val pointer: Long = native.cancelNew()
        /** Tokens delivered so far (incremented by the sink). */
        val tokens = AtomicInteger(0)
        @Volatile var isSet = false
            private set
        @Volatile var tokensAtSet = 0
            private set
        private var freed = false

        @Synchronized fun set() {
            if (isSet) return
            tokensAtSet = tokens.get()
            if (!freed) native.cancelSet(pointer)
            isSet = true
        }

        @Synchronized fun free() {
            if (!freed) {
                freed = true
                native.cancelFree(pointer)
            }
        }
    }
}
