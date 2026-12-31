package app.luna.chess.data

import app.luna.chess.data.json.Json
import app.luna.chess.data.db.Migrations
import app.luna.chess.data.json.JsonException
import app.luna.chess.data.store.AnalysisCacheSql
import app.luna.chess.data.store.CardsSql
import app.luna.chess.data.store.DailySql
import app.luna.chess.data.store.GamesSql
import app.luna.chess.data.store.NarrationCacheSql
import app.luna.chess.data.store.ReviewsSql
import app.luna.chess.data.store.SettingsSql
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class JsonTest {
    @Test fun writesLikeJsonStringify() {
        // Reference output from bun: JSON.stringify([0.1, 1e-7, 2.5, 100, 1e21, -0.5, "é\u2028\n\u0001\""])
        assertEquals("[0.1,1e-7,2.5,100,1e+21,-0.5,\"é\u2028\\n\\u0001\\\"\"]", Json.write(listOf(0.1, 1e-7, 2.5, 100.0, 1e21, -0.5, "é\u2028\n\u0001\"")))
        assertEquals("{\"a\":null,\"b\":[true,false],\"c\":{},\"d\":3}", Json.write(linkedMapOf("a" to null, "b" to listOf(true, false), "c" to emptyMap<String, Any>(), "d" to 3L)))
        assertEquals("null", Json.write(Double.NaN))
        assertEquals("\"\\\\ \\t \\b \\f \\r\"", Json.write("\\ \t \b \u000C \r"))
        assertEquals("a lone surrogate is escaped", "\"\\ud800\"", Json.write("\ud800"))
        assertEquals("\"\uD83D\uDE00\"", Json.write("\uD83D\uDE00"))
    }

    @Test fun parsesWhatItWritesAndRejectsDamage() {
        val value = linkedMapOf("s" to "x\"y\n\u2028", "n" to 42L, "d" to 2.5, "l" to listOf(1L, null, "z"), "o" to linkedMapOf("k" to false))
        assertEquals(value, Json.parse(Json.write(value)))
        assertEquals("\u00e9/", Json.parse("\"\\u00e9\\/\""))
        assertEquals(-12L, Json.parse(" -12 "))
        assertEquals(1.5e3, Json.parse("1.5e3"))
        for (bad in listOf("", "{", "[1,]", "{\"a\" 1}", "tru", "\"\\x\"", "1 2", "\"a\nb\"", "NaN")) {
            try { Json.parse(bad); fail("'$bad' is damaged") } catch (_: JsonException) {}
        }
        assertNull(Json.parseOrNull("{oops"))
    }

    @Test fun analysisCacheKeyMatchesTheDesktop() {
        // bun: sha1(JSON.stringify([fen.split(" ").slice(0, 4).join(" "), "stockfish-17", 3]))
        val fen = "rnbqkbnr/pppppppp/8/8/4P3/8/PPPP1PPP/RNBQKBNR b KQkq e3 0 1"
        assertEquals("0d22c6d9e03823e1e3f67546b5275faa8e0b6c2d", AnalysisCacheSql.cacheKey(fen, "stockfish-17", 3))
        assertEquals("the clocks do not matter", AnalysisCacheSql.cacheKey(fen, "stockfish-17", 3),
            AnalysisCacheSql.cacheKey(fen.replace(" 0 1", " 7 40"), "stockfish-17", 3))
    }
}

class SqlShapeTest {
    private fun placeholders(sql: String) = sql.count { it == '?' }

    @Test fun insertsBindEveryColumnOfTheirTable() {
        val c = Schema.columns
        assertEquals(listOf("meta", "analysis_cache", "games", "reviews", "review_plies", "cards", "card_log", "settings", "opening_prep_cache",
            "prep_studies", "prep_chapters", "prep_explorations", "prep_observations", "narration_cache",
            "daily_players", "daily_games", "daily_mistakes", "daily_sets", "daily_syncs"), c.keys.toList())
        assertEquals(c.getValue("games").size, placeholders(GamesSql.INSERT))
        assertEquals(c.getValue("reviews").size, placeholders(ReviewsSql.INSERT))
        assertEquals(c.getValue("review_plies").size, placeholders(ReviewsSql.INSERT_PLY))
        assertEquals(c.getValue("card_log").size, placeholders(CardsSql.INSERT_LOG))
        assertEquals(c.getValue("analysis_cache").size, placeholders(AnalysisCacheSql.PUT.substringBefore(" ON CONFLICT")))
        assertEquals(c.getValue("settings").size, placeholders(SettingsSql.WRITE))
        assertEquals(c.getValue("narration_cache").size, placeholders(NarrationCacheSql.PUT))
        assertEquals(c.getValue("daily_games").size, placeholders(DailySql.INSERT_GAME))
        assertEquals(c.getValue("daily_mistakes").size, placeholders(DailySql.INSERT_MISTAKE))
        // Cards name their columns; every named column exists and is bound once.
        val named = CardsSql.INSERT.substringAfter("cards (").substringBefore(")").split(",")
        assertTrue(c.getValue("cards").containsAll(named))
        assertEquals(named.size, placeholders(CardsSql.INSERT))
    }

    @Test fun queriedColumnsExist() {
        val c = Schema.columns
        assertEquals(listOf("id", "source", "source_id", "white", "black", "result", "white_elo", "black_elo", "played_at", "side", "pgn", "imported_at", "game_json"), c["games"])
        for ((table, sql) in listOf("games" to GamesSql.UPDATE, "reviews" to ReviewsSql.UPDATE, "reviews" to ReviewsSql.PROGRESS, "cards" to CardsSql.UPDATE_SCHEDULE)) {
            val set = sql.substringAfter(" SET ").substringBefore(" WHERE ").split(",").map { it.substringBefore("=").trim() }
            assertTrue("$sql sets real columns", c.getValue(table).containsAll(set))
        }
    }

    @Test fun desktopStatementsAreUsedVerbatim() {
        val desktop = DesktopSql.statements
        // Every desktop statement the phone runs, character for character apart from whitespace.
        val ported = mapOf(
            "GamesSql.GET" to GamesSql.GET, "GamesSql.FIND_BY_SOURCE" to GamesSql.FIND_BY_SOURCE,
            "GamesSql.INSERT" to GamesSql.INSERT, "GamesSql.DELETE" to GamesSql.DELETE,
            "ReviewsSql.INSERT" to ReviewsSql.INSERT, "ReviewsSql.GET" to ReviewsSql.GET, "ReviewsSql.UPDATE" to ReviewsSql.UPDATE,
            "ReviewsSql.INSERT_PLY" to ReviewsSql.INSERT_PLY, "ReviewsSql.PROGRESS" to ReviewsSql.PROGRESS,
            "CardsSql.INSERT" to CardsSql.INSERT, "CardsSql.DUE" to CardsSql.DUE, "CardsSql.NEW_GRADED_SINCE" to CardsSql.NEW_GRADED_SINCE,
            "CardsSql.GET" to CardsSql.GET, "CardsSql.UPDATE_SCHEDULE" to CardsSql.UPDATE_SCHEDULE,
            "CardsSql.INSERT_LOG" to CardsSql.INSERT_LOG, "CardsSql.STATS" to CardsSql.STATS,
            "AnalysisCacheSql.FIND" to AnalysisCacheSql.FIND, "AnalysisCacheSql.PUT" to AnalysisCacheSql.PUT,
            "AnalysisCacheSql.PRUNE" to AnalysisCacheSql.PRUNE,
            "SettingsSql.READ" to SettingsSql.READ, "SettingsSql.WRITE" to SettingsSql.WRITE,
            "Migrations.HAS_META" to Migrations.HAS_META, "Migrations.SCHEMA_VERSION" to Migrations.SCHEMA_VERSION,
        ).mapValues { DesktopSql.normalize(it.value) }
        for ((name, sql) in ported) assertTrue("$name is not a desktop statement: $sql", sql in desktop)

        // The opening studio (prep_* tables) is desktop only; the phone only keeps its tables in the schema.
        // Desktop statements the phone deliberately does not run (docs/DATA.md).
        val notPorted = setOf(
            "UPDATE reviews SET status='failed', error='Review interrupted by server restart', finished_at=? WHERE status IN ('queued','running')",
            "SELECT game_json FROM games ORDER BY imported_at DESC, id LIMIT ? OFFSET ?", // GamesSql.LIST adds the review id
            "SELECT ply_json FROM review_plies WHERE review_id=? ORDER BY ply", // ReviewsSql.PLIES keeps every column
            "SELECT 1 AS ok", // databaseHealthy
        )
        assertEquals("every desktop statement is either ported or listed", desktop.filterNot { "prep_" in it || "opening_prep_cache" in it }.toSet(), ported.values.toSet() + notPorted)
        assertTrue(listOf(CardsSql.DUE, AnalysisCacheSql.PUT, SettingsSql.WRITE, CardsSql.INSERT).all { "OVER" in it || "ON CONFLICT" in it })
    }
}

/** SQL literals from the desktop's server/db (`db.query(...)`), whitespace-normalised. */
internal object DesktopSql {
    private val dir = java.io.File(System.getProperty("luna.desktop.db") ?: "../../server/db")
    private val query = Regex("""db\.query(?:<[^()]*?>)?\(\s*(["`])(.*?)\1""", RegexOption.DOT_MATCHES_ALL)

    fun normalize(sql: String) = sql.replace(Regex("\\s+"), " ").replace("( ", "(").replace(" )", ")").trim()

    val statements: Set<String> by lazy {
        val files = java.io.File(dir, "repos").listFiles { f -> f.name.endsWith(".ts") }!!.toList() + java.io.File(dir, "index.ts")
        files.flatMap { f -> query.findAll(f.readText()).map { normalize(it.groupValues[2]) }.toList() }.toSet()
    }
}
