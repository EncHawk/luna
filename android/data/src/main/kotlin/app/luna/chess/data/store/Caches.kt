package app.luna.chess.data.store

import android.database.sqlite.SQLiteDatabase
import app.luna.chess.data.db.inTransaction
import app.luna.chess.data.db.queryRow
import app.luna.chess.data.db.queryRows
import app.luna.chess.data.db.write
import app.luna.chess.data.json.Json
import java.security.MessageDigest

/**
 * Stored engine analysis (port of server/db/repos/cache.ts). The result stays opaque JSON (the desktop
 * `AnalysisResult`) until the engine types land; readers parse it and skip damaged rows, as the desktop does.
 */
interface AnalysisCacheStore {
    /** The shallowest stored result at least as deep and wide as asked for that [parse] accepts. */
    fun <T : Any> find(fen: String, engine: String, depth: Int, multiPv: Int, parse: (String) -> T?): T?
    /** Stores a result; an existing key is replaced only by a result at least as deep (or for another FEN). */
    fun put(key: String, fen: String, engine: String, depth: Int, multiPv: Int, resultJson: String)
}

object AnalysisCacheSql {
    const val DEFAULT_LIMIT = 200_000

    const val FIND = "SELECT result_json FROM analysis_cache WHERE fen = ? AND engine = ? AND depth >= CAST(? AS INTEGER) " +
        "AND multipv >= CAST(? AS INTEGER) ORDER BY depth, multipv, key"
    // The desktop upsert (ON CONFLICT ... DO UPDATE ... WHERE) needs SQLite 3.24; the same rule as a read then a write.
    const val EXISTING = "SELECT fen, depth FROM analysis_cache WHERE key = ?"
    const val INSERT = "INSERT INTO analysis_cache VALUES (?, ?, ?, ?, ?, ?, ?)"
    const val UPDATE = "UPDATE analysis_cache SET fen=?, depth=?, multipv=?, result_json=?, created_at=? WHERE key=?"
    const val PRUNE = "DELETE FROM analysis_cache WHERE key IN (SELECT key FROM analysis_cache ORDER BY created_at DESC, rowid DESC LIMIT -1 OFFSET ?)"

    /** Desktop `excluded.depth >= analysis_cache.depth OR excluded.fen != analysis_cache.fen`. */
    fun replaces(oldFen: String, oldDepth: Int, newFen: String, newDepth: Int): Boolean = newDepth >= oldDepth || newFen != oldFen

    /** server/engine/cache.ts `cacheKey`: SHA-1 hex of `JSON.stringify([first four FEN fields, engine, multipv])`. */
    fun cacheKey(fen: String, engine: String, multiPv: Int): String =
        sha1Hex(Json.write(listOf(fen.split(" ").take(4).joinToString(" "), engine, multiPv)))
}

internal fun sha1Hex(text: String): String =
    MessageDigest.getInstance("SHA-1").digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

class SqliteAnalysisCache(
    private val db: SQLiteDatabase,
    private val limit: Int = AnalysisCacheSql.DEFAULT_LIMIT,
    private val clock: () -> Long = System::currentTimeMillis,
) : AnalysisCacheStore {
    override fun <T : Any> find(fen: String, engine: String, depth: Int, multiPv: Int, parse: (String) -> T?): T? {
        val rows = db.queryRows(AnalysisCacheSql.FIND, arrayOf(fen, engine, depth.toString(), multiPv.toString())) { it.string("result_json") }
        for (json in rows) {
            val parsed = try { parse(json) } catch (_: Exception) { null } // discard incompatible or damaged entries
            if (parsed != null) return parsed
        }
        return null
    }

    override fun put(key: String, fen: String, engine: String, depth: Int, multiPv: Int, resultJson: String) = db.inTransaction {
        val now = clock()
        val old = db.queryRow(AnalysisCacheSql.EXISTING, arrayOf(key)) { it.string("fen") to it.int("depth") }
        when {
            old == null -> db.write(AnalysisCacheSql.INSERT, key, fen, engine, depth, multiPv, resultJson, now)
            AnalysisCacheSql.replaces(old.first, old.second, fen, depth) -> db.write(AnalysisCacheSql.UPDATE, fen, depth, multiPv, resultJson, now, key)
        }
        db.write(AnalysisCacheSql.PRUNE, limit)
        Unit
    }
}

/** A finished narration (desktop `explain.ts` Result); claims and metrics stay opaque JSON until A6/A8 types land. */
data class NarrationEntry(val text: String, val mode: String, val claimsJson: String, val metricsJson: String)

/** Narrations by their desktop cache key (SHA-1 over the canonical request JSON, computed by the narrator). */
interface NarrationCacheStore {
    fun get(key: String): NarrationEntry?
    fun put(key: String, entry: NarrationEntry)
}

object NarrationCacheSql {
    /** Rows kept on disk; the narrator's in-memory LRU holds 256 like the desktop. */
    const val DEFAULT_LIMIT = 2_000
    const val GET = "SELECT text, mode, claims_json, metrics_json FROM narration_cache WHERE key = ?"
    const val PUT = "INSERT OR REPLACE INTO narration_cache VALUES (?, ?, ?, ?, ?, ?)"
    const val PRUNE = "DELETE FROM narration_cache WHERE key IN (SELECT key FROM narration_cache ORDER BY created_at DESC, rowid DESC LIMIT -1 OFFSET ?)"
}

class SqliteNarrationCache(
    private val db: SQLiteDatabase,
    private val limit: Int = NarrationCacheSql.DEFAULT_LIMIT,
    private val clock: () -> Long = System::currentTimeMillis,
) : NarrationCacheStore {
    override fun get(key: String): NarrationEntry? = db.queryRow(NarrationCacheSql.GET, arrayOf(key)) {
        NarrationEntry(it.string("text"), it.string("mode"), it.string("claims_json"), it.string("metrics_json"))
    }

    override fun put(key: String, entry: NarrationEntry) = db.inTransaction {
        db.write(NarrationCacheSql.PUT, key, entry.text, entry.mode, entry.claimsJson, entry.metricsJson, clock())
        db.write(NarrationCacheSql.PRUNE, limit)
        Unit
    }
}

/**
 * The narrator's cache: [capacity] entries in memory (desktop: 256, the oldest insertion is evicted and a hit
 * does not refresh an entry) in front of the table, so a narration survives a restart and a hit costs no disk read.
 */
class NarrationCache(private val store: NarrationCacheStore, private val capacity: Int = 256) : NarrationCacheStore {
    private val memory = object : LinkedHashMap<String, NarrationEntry>(capacity, 0.75f, false) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, NarrationEntry>?) = size > capacity
    }

    override fun get(key: String): NarrationEntry? {
        synchronized(memory) { memory[key]?.let { return it } }
        val stored = store.get(key) ?: return null
        synchronized(memory) { memory[key] = stored }
        return stored
    }

    override fun put(key: String, entry: NarrationEntry) {
        synchronized(memory) { memory[key] = entry }
        store.put(key, entry)
    }
}
