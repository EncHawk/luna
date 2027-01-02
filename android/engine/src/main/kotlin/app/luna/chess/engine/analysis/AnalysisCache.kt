package app.luna.chess.engine.analysis

import java.security.MessageDigest

/** Port of server/engine/cache.ts plus the find/put rules of server/db/repos/cache.ts. */

/** `JSON.stringify` for the strings, ints and nulls used in cache keys and identities. */
internal object JsJson {
    fun array(vararg items: Any?): String = items.joinToString(",", "[", "]") { value(it) }

    private fun value(v: Any?): String = when (v) {
        null -> "null"
        is String -> string(v)
        is Int, is Long -> v.toString()
        is Boolean -> v.toString()
        else -> throw IllegalArgumentException("Unsupported JSON value ${v::class}")
    }

    fun string(s: String): String {
        val sb = StringBuilder(s.length + 2).append('"')
        var i = 0
        while (i < s.length) {
            val c = s[i]
            when {
                c == '"' -> sb.append("\\\"")
                c == '\\' -> sb.append("\\\\")
                c == '\b' -> sb.append("\\b")
                c == '\u000C' -> sb.append("\\f")
                c == '\n' -> sb.append("\\n")
                c == '\r' -> sb.append("\\r")
                c == '\t' -> sb.append("\\t")
                c < ' ' -> sb.append("\\u%04x".format(c.code))
                // Well-formed JSON.stringify (ES2019) escapes lone surrogates.
                c.isHighSurrogate() && i + 1 < s.length && s[i + 1].isLowSurrogate() -> { sb.append(c).append(s[i + 1]); i++ }
                c.isSurrogate() -> sb.append("\\u%04x".format(c.code))
                else -> sb.append(c)
            }
            i++
        }
        return sb.append('"').toString()
    }
}

/** SHA-1 of `[first four FEN fields, engine identity, multipv]`: clocks never split the cache. */
fun cacheKey(fen: String, engine: String, multipv: Int): String {
    val json = JsJson.array(fen.split(" ").take(4).joinToString(" "), engine, multipv)
    return MessageDigest.getInstance("SHA-1").digest(json.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
}

/** Storage for the analysis cache (SQLite in :data later, [InMemoryCacheRepository] until then). */
interface CacheRepository {
    /** Shallowest stored result for exactly [fen] and [engine] with at least [depth] and [multipv]. */
    fun find(fen: String, engine: String, depth: Int, multipv: Int): AnalysisResult?
    fun put(key: String, fen: String, engine: String, result: AnalysisResult)
}

class AnalysisCache(private val repository: CacheRepository) {
    fun get(fen: String, engine: String, depth: Int, multipv: Int): AnalysisResult? {
        val result = repository.find(fen, engine, depth, multipv) ?: return null
        val lines = result.lines.take(multipv)
        return result.copy(fen = fen, multipv = multipv, lines = lines, score = lines.firstOrNull()?.score ?: result.score)
    }

    fun put(engine: String, result: AnalysisResult) {
        if (result.terminal == null && result.lines.isNotEmpty()) {
            repository.put(cacheKey(result.fen, engine, result.multipv), result.fen, engine, result)
        }
    }
}

/**
 * Same rules as the desktop SQLite repository: upsert by key (replacing only with an equal or deeper result,
 * or a different FEN), and keep the newest [limit] rows (the phone cap is 20,000, spec 2.5).
 */
class InMemoryCacheRepository(private val limit: Int = 20_000) : CacheRepository {
    private class Row(val key: String, val fen: String, val engine: String, val result: AnalysisResult, val stamp: Long)

    private val rows = LinkedHashMap<String, Row>()
    private var clock = 0L

    val size: Int @Synchronized get() = rows.size

    @Synchronized
    override fun find(fen: String, engine: String, depth: Int, multipv: Int): AnalysisResult? =
        rows.values
            .filter { it.fen == fen && it.engine == engine && it.result.depth >= depth && it.result.multipv >= multipv }
            .minWithOrNull(compareBy<Row>({ it.result.depth }, { it.result.multipv }, { it.key }))
            ?.result

    @Synchronized
    override fun put(key: String, fen: String, engine: String, result: AnalysisResult) {
        val old = rows[key]
        if (old == null || result.depth >= old.result.depth || fen != old.fen) {
            rows.remove(key)
            rows[key] = Row(key, fen, old?.engine ?: engine, result, clock++)
        }
        while (rows.size > limit) {
            val oldest = rows.values.minByOrNull { it.stamp } ?: break
            rows.remove(oldest.key)
        }
    }
}
