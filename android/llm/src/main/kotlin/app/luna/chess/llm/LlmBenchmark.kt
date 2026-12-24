package app.luna.chess.llm

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList

/** One benchmark prompt: a full narrator conversation (system prompt, worked examples, brief). */
data class BenchBrief(val name: String, val messages: List<ChatMessage>)

data class BriefResult(
    val name: String,
    val prefixHit: Boolean,
    val prefixTokens: Int,
    val prefixEvalMs: Double,
    val promptTokens: Int,
    val generatedTokens: Int,
    val ttftMs: Double,
    val tokensPerSecond: Double,
    val totalMs: Double,
    val status: Int,
    val text: String,
)

data class CancelResult(val piecesBeforeCancel: Int, val tokensAfterCancel: Int, val stopMs: Double) {
    /** Acceptance: generation stops within one token of the cancel. */
    val ok: Boolean get() = tokensAfterCancel in 0..1
}

data class PrefixEquality(val name: String, val cachedPath: String, val equal: Boolean, val firstDifference: Int)

data class BenchReport(
    val systemInfo: String,
    val threads: Int,
    val nCtx: Int,
    val loadMs: Long,
    val rssBeforeLoadKb: Long,
    val rssAfterLoadKb: Long,
    val peakRssKb: Long,
    val modelInfo: LongArray,
    val briefs: List<BriefResult>,
    val cancel: CancelResult?,
    val prefixEquality: List<PrefixEquality>,
    val lowRamGivesTemplate: Boolean,
    val lowRamReason: String,
) {
    val streamOk: Boolean get() = briefs.isNotEmpty() && briefs.all { it.text.isNotBlank() && it.status >= 0 }
    val prefixOk: Boolean get() = prefixEquality.isNotEmpty() && prefixEquality.all { it.equal }
    fun medianTtftMs(warm: Boolean) = median(briefs.filter { it.prefixHit == warm }.map { it.ttftMs })
    fun medianTokensPerSecond() = median(briefs.map { it.tokensPerSecond }.filter { it > 0 })

    fun toJson(): String = Json.obj(
        "systemInfo" to systemInfo,
        "threads" to threads,
        "nCtx" to nCtx,
        "loadMs" to loadMs,
        "rssBeforeLoadKb" to rssBeforeLoadKb,
        "rssAfterLoadKb" to rssAfterLoadKb,
        "peakRssKb" to peakRssKb,
        "model" to Json.obj(
            "bytes" to modelInfo.getOrElse(0) { -1 },
            "params" to modelInfo.getOrElse(1) { -1 },
            "nCtx" to modelInfo.getOrElse(2) { -1 },
            "nCtxTrain" to modelInfo.getOrElse(3) { -1 },
        ),
        "summary" to Json.obj(
            "briefs" to briefs.size,
            "medianTtftWarmMs" to medianTtftMs(true),
            "medianTtftColdMs" to medianTtftMs(false),
            "medianTokensPerSecond" to medianTokensPerSecond(),
            "peakRssMb" to peakRssKb / 1024.0,
            "streamOk" to streamOk,
            "cancelOk" to (cancel?.ok ?: false),
            "prefixEqualOk" to prefixOk,
            "lowRamGivesTemplate" to lowRamGivesTemplate,
        ),
        "briefResults" to briefs.map {
            Json.obj(
                "name" to it.name, "prefixHit" to it.prefixHit, "prefixTokens" to it.prefixTokens,
                "prefixEvalMs" to it.prefixEvalMs, "promptTokens" to it.promptTokens,
                "generatedTokens" to it.generatedTokens, "ttftMs" to it.ttftMs,
                "tokensPerSecond" to it.tokensPerSecond, "totalMs" to it.totalMs, "status" to it.status,
                "text" to it.text,
            )
        },
        "cancel" to cancel?.let {
            Json.obj("piecesBeforeCancel" to it.piecesBeforeCancel, "tokensAfterCancel" to it.tokensAfterCancel, "stopMs" to it.stopMs, "ok" to it.ok)
        },
        "prefixEquality" to prefixEquality.map {
            Json.obj("name" to it.name, "cachedPath" to it.cachedPath, "equal" to it.equal, "firstDifference" to it.firstDifference)
        },
        "lowRam" to Json.obj("template" to lowRamGivesTemplate, "reason" to lowRamReason),
    ).text

    private companion object {
        fun median(xs: List<Double>): Double {
            if (xs.isEmpty()) return 0.0
            val s = xs.sorted()
            return if (s.size % 2 == 1) s[s.size / 2] else (s[s.size / 2 - 1] + s[s.size / 2]) / 2
        }
    }
}

/**
 * The A8 benchmark and on-device acceptance run (spec 2.4 targets, section 5 A8 row). Also the Settings
 * "benchmark" button (A11). Steps, all at temperature 0 so outputs are comparable:
 *
 * 1. load: load ms, RSS before and after;
 * 2. stream every brief: TTFT (cold prefix vs restored prefix), tok/s, text;
 * 3. cancel: stop after a few pieces, count tokens produced after the flag (must be at most 1);
 * 4. prefix equality: for the first two briefs of each level, the cached-prefix output must equal the output
 *    of a runtime with the prefix cache off (whole prompt evaluated at once);
 * 5. fake low RAM: a gate with `isLowRamDevice` must give template mode without loading anything.
 *
 * Runs one runtime at a time, so only one model copy is ever resident.
 */
class LlmBenchmark(
    private val native: NativeLlm,
    private val baseConfig: LlamaConfig,
    private val deviceGate: () -> GateInputs,
    private val maxTokens: Int = 150,
    private val log: (String) -> Unit = {},
) {
    suspend fun run(briefs: List<BenchBrief>): BenchReport {
        require(briefs.isNotEmpty()) { "no briefs" }
        val greedy = GenerationOptions(maxTokens = maxTokens, temperature = 0.0)
        native.resetPeakRss()
        val rssBefore = native.memoryUsageKb()[0]

        val cached = LlamaRuntime(baseConfig.copy(prefixCache = true), native, deviceGate)
        val results = ArrayList<BriefResult>()
        var cancel: CancelResult? = null
        var rssAfter = -1L
        var loadMs = -1L
        var modelInfo = LongArray(0)
        try {
            cached.ensureReady()
            loadMs = cached.loadMs
            modelInfo = cached.modelInfo()
            rssAfter = native.memoryUsageKb()[0]
            log("loaded in $loadMs ms, rss ${rssAfter / 1024} MB")
            for (b in briefs) {
                val text = cached.generate(b.messages, greedy).toList().joinToString("")
                val r = cached.lastReport!!
                results += BriefResult(
                    b.name, r.prefixHit, r.prefixTokens, r.prefixEvalMs, r.native.promptTokens, r.native.generatedTokens,
                    r.ttftMs, r.native.tokensPerSecond, r.native.totalUs / 1000.0, r.native.status, text,
                )
                log("${b.name}: ttft %.0f ms, %.1f tok/s, %d tokens, prefix %s".format(
                    r.ttftMs, r.native.tokensPerSecond, r.native.generatedTokens, if (r.prefixHit) "hit" else "eval"))
            }
            cancel = cancelProbe(cached, briefs.first(), greedy)
            log("cancel: $cancel")
        } finally {
            cached.stop()
            cached.close()
        }

        val equality = prefixEquality(briefs, results, greedy)
        val (lowRam, lowRamReason) = lowRamCheck(briefs.first(), greedy)
        val info = runCatching { native.systemInfo() }.getOrDefault("")
        val usage = native.memoryUsageKb()
        return BenchReport(
            systemInfo = info,
            threads = baseConfig.nThreads,
            nCtx = baseConfig.nCtx,
            loadMs = loadMs,
            rssBeforeLoadKb = rssBefore,
            rssAfterLoadKb = rssAfter,
            peakRssKb = usage.getOrElse(1) { -1 },
            modelInfo = modelInfo,
            briefs = results,
            cancel = cancel,
            prefixEquality = equality,
            lowRamGivesTemplate = lowRam,
            lowRamReason = lowRamReason,
        )
    }

    private suspend fun cancelProbe(rt: LlamaRuntime, brief: BenchBrief, opts: GenerationOptions): CancelResult {
        val pieces = 5
        val got = rt.generate(brief.messages, opts).take(pieces).toList()
        val t0 = System.nanoTime()
        rt.generating.first { !it }
        val stopMs = (System.nanoTime() - t0) / 1e6
        val r = rt.lastReport!!
        return CancelResult(got.size, r.tokensAfterCancel, stopMs)
    }

    /** Whole-prompt runtime (cache off) versus the cached runs above, for the first two briefs of each level. */
    private suspend fun prefixEquality(
        briefs: List<BenchBrief>,
        cachedResults: List<BriefResult>,
        opts: GenerationOptions,
    ): List<PrefixEquality> {
        val byPrefix = LinkedHashMap<String, MutableList<Int>>()
        briefs.forEachIndexed { i, b -> byPrefix.getOrPut(PrefixCache.keyOf(ChatFormatter.split(b.messages).first)) { ArrayList() } += i }
        val picks = byPrefix.values.flatMap { it.take(2) }
        val whole = LlamaRuntime(baseConfig.copy(prefixCache = false), native, deviceGate)
        try {
            whole.ensureReady()
            return picks.map { i ->
                val text = whole.generate(briefs[i].messages, opts).toList().joinToString("")
                val ref = cachedResults[i]
                val diff = text.zip(ref.text).indexOfFirst { (a, b) -> a != b }
                    .let { if (it < 0 && text.length != ref.text.length) minOf(text.length, ref.text.length) else it }
                PrefixEquality(briefs[i].name, if (ref.prefixHit) "restored" else "evaluated", diff < 0, diff)
                    .also { log("prefix equality ${it.name} (${it.cachedPath}): ${it.equal}") }
            }
        } finally {
            whole.stop()
            whole.close()
        }
    }

    private suspend fun lowRamCheck(brief: BenchBrief, opts: GenerationOptions): Pair<Boolean, String> {
        var loads = 0
        val counting = object : NativeLlm by native {
            override fun load(path: String, nCtx: Int, nThreads: Int, nBatch: Int): Long {
                loads++
                return native.load(path, nCtx, nThreads, nBatch)
            }
        }
        val rt = LlamaRuntime(baseConfig, counting, { deviceGate().copy(isLowRamDevice = true) })
        try {
            rt.generate(brief.messages, opts).toList()
            return false to "generated"
        } catch (e: TemplateFallbackException) {
            return (loads == 0 && rt.state.value == RuntimeState.TEMPLATE) to e.reason.name
        } finally {
            rt.close()
        }
    }
}

/** Minimal JSON writer for the benchmark report (no JSON library in :llm). */
internal object Json {
    fun obj(vararg pairs: Pair<String, Any?>): Raw =
        Raw(pairs.joinToString(",", "{", "}") { (k, v) -> "${str(k)}:${value(v)}" })

    class Raw(val text: String) {
        override fun toString() = text
    }

    fun value(v: Any?): String = when (v) {
        null -> "null"
        is Raw -> v.text
        is String -> str(v)
        is Boolean -> v.toString()
        is Double -> if (v.isFinite()) "%.3f".format(java.util.Locale.ROOT, v) else "null"
        is Float -> value(v.toDouble())
        is Number -> v.toString()
        is List<*> -> v.joinToString(",", "[", "]") { value(it) }
        else -> str(v.toString())
    }

    fun str(s: String): String {
        val b = StringBuilder(s.length + 2).append('"')
        for (c in s) {
            when (c) {
                '"' -> b.append("\\\"")
                '\\' -> b.append("\\\\")
                '\n' -> b.append("\\n")
                '\r' -> b.append("\\r")
                '\t' -> b.append("\\t")
                else -> if (c < ' ') b.append("\\u%04x".format(c.code)) else b.append(c)
            }
        }
        return b.append('"').toString()
    }
}
