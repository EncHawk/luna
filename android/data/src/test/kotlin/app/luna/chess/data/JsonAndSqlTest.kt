package app.luna.chess.data

import app.luna.chess.data.json.Json
import app.luna.chess.data.json.JsonException
import app.luna.chess.data.store.AnalysisCacheSql
import app.luna.chess.data.store.CardsSql
import app.luna.chess.data.store.GamesSql
import app.luna.chess.data.store.NarrationCacheSql
import app.luna.chess.data.store.ReviewsSql
import app.luna.chess.data.store.SettingsSql
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
        assertEquals(listOf("meta", "analysis_cache", "games", "reviews", "review_plies", "cards", "card_log", "settings", "narration_cache"), c.keys.toList())
        assertEquals(c.getValue("games").size, placeholders(GamesSql.INSERT))
        assertEquals(c.getValue("reviews").size, placeholders(ReviewsSql.INSERT))
        assertEquals(c.getValue("review_plies").size, placeholders(ReviewsSql.INSERT_PLY))
        assertEquals(c.getValue("card_log").size, placeholders(CardsSql.INSERT_LOG))
        assertEquals(c.getValue("analysis_cache").size, placeholders(AnalysisCacheSql.INSERT))
        assertEquals(c.getValue("settings").size, placeholders(SettingsSql.WRITE))
        assertEquals(c.getValue("narration_cache").size, placeholders(NarrationCacheSql.PUT))
        // Cards name their columns; every named column exists and is bound once.
        val named = CardsSql.INSERT.substringAfter("cards (").substringBefore(")").split(",")
        assertTrue(c.getValue("cards").containsAll(named))
        assertEquals(named.size, placeholders(CardsSql.INSERT))
    }

    @Test fun queriedColumnsExist() {
        val c = Schema.columns
        assertEquals(listOf("id", "source", "source_id", "white", "black", "result", "white_elo", "black_elo", "played_at", "side", "pgn", "imported_at", "game_json"), c["games"])
        for ((table, sql) in listOf("reviews" to ReviewsSql.UPDATE, "reviews" to ReviewsSql.PROGRESS, "cards" to CardsSql.UPDATE_SCHEDULE, "analysis_cache" to AnalysisCacheSql.UPDATE)) {
            val set = sql.substringAfter(" SET ").substringBefore(" WHERE ").split(",").map { it.substringBefore("=").trim() }
            assertTrue("$sql sets real columns", c.getValue(table).containsAll(set))
        }
    }

    @Test fun numericQueryArgumentsAreCast() {
        // rawQuery binds strings: a bare '?' compared with a computed integer, or used in LIMIT, misbehaves.
        for (sql in listOf(GamesSql.LIST, CardsSql.DUE_CANDIDATES, CardsSql.NEW_GRADED_SINCE, AnalysisCacheSql.FIND)) {
            assertTrue(sql, "CAST(? AS INTEGER)" in sql)
        }
        assertFalse("no upsert syntax (SQLite 3.24 / Android 11)", listOf(CardsSql.INSERT, SettingsSql.WRITE, AnalysisCacheSql.INSERT, NarrationCacheSql.PUT).any { "ON CONFLICT" in it })
        assertFalse("no window functions (SQLite 3.25 / Android 11)", CardsSql.DUE_CANDIDATES.contains(" OVER "))
    }

    @Test fun cacheReplacementRule() {
        assertTrue(AnalysisCacheSql.replaces("f", 18, "f", 18))
        assertTrue(AnalysisCacheSql.replaces("f", 18, "f", 20))
        assertFalse("a shallower result never replaces a deeper one", AnalysisCacheSql.replaces("f", 20, "f", 18))
        assertTrue("another FEN under the same key always replaces", AnalysisCacheSql.replaces("f", 20, "g", 10))
    }
}
