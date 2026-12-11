package app.luna.chess.llm

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Host stand-in for libluna_llm.so. Tokens are UTF-8 bytes; the "KV state" is the token sequence itself, so
 * tests can check that the restored-prefix path hands generation exactly the same context as a whole prompt.
 * Tracks every cancel flag and state blob to catch leaks and use-after-free.
 */
class FakeNativeLlm(
    /** Pieces emitted in order, one per token. */
    @Volatile var pieces: List<ByteArray> = listOf("Hello", " world", ".").map { it.toByteArray() },
    /** Repeat [pieces] until maxTokens or cancel. */
    @Volatile var endless: Boolean = false,
    @Volatile var tokenDelayMs: Long = 0,
) : NativeLlm {
    @Volatile var failLoad = false
    @Volatile var restoreFails = false
    @Volatile var stateSaveFails = false
    /** Tokenize "\n<" as one token, so a prefix/suffix split no longer tokenizes like the whole prompt. */
    @Volatile var mergeAcrossSplit = false
    /** The next N generate calls fail with DECODE_ERROR. */
    val decodeErrors = AtomicInteger(0)

    val loads = AtomicInteger()
    val unloads = AtomicInteger()
    val evalPrefixCalls = AtomicInteger()
    val restores = AtomicInteger()
    val liveBlobs = ConcurrentHashMap<Long, List<Int>>()
    val liveFlags = ConcurrentHashMap<Long, AtomicBoolean>()
    val flagsCreated = AtomicInteger()
    val setAfterFree = AtomicInteger()
    @Volatile var lastContext: List<Int> = emptyList()
    @Volatile var lastLoadThreads = 0

    private val ids = AtomicLong(100)
    private var loaded = 0L
    private val seq = ArrayList<Int>()
    private val freedFlags = ConcurrentHashMap.newKeySet<Long>()

    fun bytesOf(text: String): List<Int> = tokenizeText(text).toList()

    private fun tokenizeText(text: String): IntArray {
        val b = text.toByteArray(Charsets.UTF_8).map { it.toInt() and 0xFF }
        if (!mergeAcrossSplit) return b.toIntArray()
        val out = ArrayList<Int>()
        var i = 0
        while (i < b.size) {
            if (i + 1 < b.size && b[i] == '\n'.code && b[i + 1] == '<'.code) { out += 1000; i += 2 } else { out += b[i]; i++ }
        }
        return out.toIntArray()
    }

    override fun load(path: String, nCtx: Int, nThreads: Int, nBatch: Int): Long {
        loads.incrementAndGet()
        lastLoadThreads = nThreads
        if (failLoad) throw IllegalStateException("llama_model_load_from_file failed: $path")
        check(loaded == 0L) { "double load" }
        loaded = ids.incrementAndGet()
        return loaded
    }

    override fun unload(handle: Long) {
        check(handle == loaded) { "unload of unknown handle" }
        unloads.incrementAndGet()
        loaded = 0L
        seq.clear()
    }

    private fun live(h: Long) = check(h != 0L && h == loaded) { "handle $h not loaded" }

    override fun tokenize(handle: Long, text: String): IntArray { live(handle); return tokenizeText(text) }

    override fun clear(handle: Long) { live(handle); seq.clear() }

    override fun evalPrefix(handle: Long, tokens: IntArray, cancel: Long): Int {
        live(handle)
        evalPrefixCalls.incrementAndGet()
        seq.clear()
        if (flag(cancel).get()) return NativeGenStats.CANCELLED
        seq.addAll(tokens.toList())
        return NativeGenStats.EOG
    }

    override fun stateSave(handle: Long): Long {
        live(handle)
        if (stateSaveFails) return 0L
        val id = ids.incrementAndGet()
        liveBlobs[id] = seq.toList()
        return id
    }

    override fun stateRestore(handle: Long, blob: Long): Boolean {
        live(handle)
        restores.incrementAndGet()
        val s = checkNotNull(liveBlobs[blob]) { "restore of freed blob $blob" }
        seq.clear()
        if (restoreFails) return false
        seq.addAll(s)
        return true
    }

    override fun stateSize(blob: Long): Long = (liveBlobs[blob]?.size ?: 0).toLong() * 4

    override fun stateFree(blob: Long) { checkNotNull(liveBlobs.remove(blob)) { "double free of blob $blob" } }

    override fun cancelNew(): Long {
        val id = ids.incrementAndGet()
        liveFlags[id] = AtomicBoolean(false)
        flagsCreated.incrementAndGet()
        return id
    }

    override fun cancelSet(flag: Long) {
        if (flag in freedFlags) setAfterFree.incrementAndGet() else flag(flag).set(true)
    }

    override fun cancelFree(flag: Long) {
        checkNotNull(liveFlags.remove(flag)) { "double free of flag $flag" }
        freedFlags += flag
    }

    private fun flag(id: Long) = checkNotNull(liveFlags[id]) { "flag $id not live" }

    override fun generate(handle: Long, tokens: IntArray, maxTokens: Int, sampling: SamplingParams, cancel: Long, sink: TokenSink): NativeGenStats {
        live(handle)
        val f = flag(cancel)
        if (decodeErrors.getAndUpdate { if (it > 0) it - 1 else 0 } > 0) {
            return NativeGenStats(NativeGenStats.DECODE_ERROR, tokens.size, 0, 0, 0, 0, 0)
        }
        seq.addAll(tokens.toList())
        lastContext = seq.toList()
        var n = 0
        var status = NativeGenStats.MAX_TOKENS
        val p = pieces
        while (n < maxTokens) {
            if (f.get()) { status = NativeGenStats.CANCELLED; break }
            if (!endless && n >= p.size) { status = NativeGenStats.EOG; break }
            sink.onToken(p[n % p.size])
            n++
            seq += 2000 + n
            if (tokenDelayMs > 0) Thread.sleep(tokenDelayMs)
        }
        return NativeGenStats(status, tokens.size, n, 1000, 2000, 10_000L * maxOf(0, n - 1), 3000 + 10_000L * n)
    }

    override fun memoryUsageKb(): LongArray = longArrayOf(150_000, 400_000)
    override fun resetPeakRss(): Boolean = true
    override fun modelInfo(handle: Long): LongArray { live(handle); return longArrayOf(229_312_224, 354_000_000, 4096, 128_000) }
    override fun systemInfo(): String = "fake: NEON = 1 | DOTPROD = 1"
}
