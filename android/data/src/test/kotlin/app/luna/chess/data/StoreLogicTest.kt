package app.luna.chess.data

import app.luna.chess.coach.pgn.Pgn
import app.luna.chess.core.CardState
import app.luna.chess.core.GameSource
import app.luna.chess.core.ReviewStatus
import app.luna.chess.core.model.Side
import app.luna.chess.data.db.MapRow
import app.luna.chess.data.json.Json
import app.luna.chess.data.json.obj
import app.luna.chess.data.store.CardSchedule
import app.luna.chess.data.store.CardSource
import app.luna.chess.data.store.CardsLogic
import app.luna.chess.data.store.CardsSql
import app.luna.chess.data.store.Codes
import app.luna.chess.data.store.GameJson
import app.luna.chess.data.store.NarrationCache
import app.luna.chess.data.store.NarrationCacheStore
import app.luna.chess.data.store.NarrationEntry
import app.luna.chess.data.store.ReviewsSql
import app.luna.chess.data.store.StoredCard
import app.luna.chess.data.store.StoredReviewPly
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

class GameJsonTest {
    private val pgn = """
        [Event "Club"]
        [White "Ann"]
        [Black "Bo"]
        [Result "1-0"]
        [WhiteElo "1610"]
        [BlackElo "?"]
        [UTCDate "2026.12.01"]

        1. e4 e5 2. Qh5 Nc6 3. Bc4 Nf6 4. Qxf7# 1-0
    """.trimIndent()

    @Test fun savedGameMatchesTheDesktopShape() {
        val parsed = Pgn.parsePgnText(pgn).single()
        val game = GameJson.fromParsed(parsed, "g1", GameSource.PGN, Side.WHITE)
        assertEquals(1610, game.summary.whiteElo)
        assertNull("'?' is not a rating", game.summary.blackElo)
        assertEquals("UTCDate wins over Date", "2026.12.01", game.summary.playedAt)
        assertEquals(7, game.summary.plyCount)

        val json = GameJson.encode(game)
        val o = Json.parse(json).obj()
        assertEquals(listOf("initialFen", "plies", "headers", "white", "black", "result", "warnings", "id", "source", "plyCount", "side", "whiteElo", "playedAt"), o.keys.toList())
        assertEquals("pgn", o["source"]); assertEquals("w", o["side"])
        assertEquals("Qxf7#", (o["plies"] as List<*>).last().obj()["san"])
        assertFalse("the PGN text has its own column", "pgn" in o)

        val back = GameJson.decode(json, reviewId = "r1")
        assertEquals(game.copy(summary = game.summary.copy(reviewId = "r1")), back)
        assertEquals(back.summary, GameJson.decodeSummary(json, "r1"))
    }

    @Test fun ratingsAndCodes() {
        assertEquals(2100, GameJson.rating("2100"))
        for (bad in listOf(null, "", "?", "-5", "15.5", "99999999999")) assertNull(bad, GameJson.rating(bad))
        assertEquals("chesscom", Codes.source(GameSource.CHESSCOM))
        assertEquals(GameSource.LICHESS, Codes.source("lichess"))
        assertEquals(Side.BLACK, Codes.side("b")); assertNull(Codes.side(null))
        assertEquals("only_move", Codes.CLASSIFICATIONS.last())
        assertEquals(listOf("ignored_threat", "hung_piece", "missed_tactic", "missed_mate", "allowed_tactic", "king_exposed", "endgame_technique", "positional"), Codes.THEME_TAGS)
        assertEquals(ReviewStatus.CANCELLED, Codes.status("cancelled"))
    }
}

class ReviewRowsTest {
    private val ply = StoredReviewPly(
        ply = 3, color = Side.WHITE, fenBefore = "a", fenAfter = "b", uci = "d1h5", san = "Qh5", winBefore = 52.0, winAfter = 40.5,
        loss = 11.5, classification = "mistake", flagsJson = "[]", bestUci = "g1f3", analysisJson = "{}", tagsJson = "[\"positional\"]", plyJson = "{\"ply\":3}",
    )

    @Test fun plyRowsRoundTrip() {
        val columns = Schema.columns.getValue("review_plies")
        val row = MapRow(columns.zip(ReviewsSql.plyArgs("r1", ply).toList()).toMap())
        assertEquals("r1", row.string("review_id"))
        assertEquals("w", row.string("color"))
        assertEquals(ply, ReviewsSql.ply(row))
    }

    @Test fun reviewRowAndCounts() {
        val row = MapRow(mapOf(
            "id" to "r1", "game_id" to "g1", "status" to "running", "depth" to 16L, "multipv" to 3L, "side" to null,
            "progress_done" to 3L, "progress_total" to 7L, "accuracy_white" to 81.5, "accuracy_black" to null, "error" to null,
            "created_at" to 1000L, "finished_at" to null,
        ))
        val review = ReviewsSql.review(row, listOf(ply, ply.copy(ply = 5, classification = "blunder"), ply.copy(ply = 7, classification = "mistake")))
        assertEquals(ReviewStatus.RUNNING, review.status)
        assertNull(review.side); assertNull(review.accuracyBlack); assertNull(review.finishedAt)
        assertEquals(mapOf("best" to 0, "good" to 0, "inaccuracy" to 0, "mistake" to 2, "blunder" to 1, "only_move" to 0), review.counts)
        assertEquals(setOf(ReviewStatus.DONE, ReviewStatus.FAILED, ReviewStatus.CANCELLED), ReviewsSql.TERMINAL)
    }
}

class CardsLogicTest {
    private fun card(id: String, due: Long, lastQuality: Int?, reps: Int = 0) = StoredCard(
        id, CardSource("fen-$id", "e2e4", listOf("e2e4"), "d2d4", listOf("positional"), "opening", null, null),
        createdAt = 0, schedule = CardSchedule(due, 0, 2.5, reps, 0, lastQuality),
    )

    @Test fun dueKeepsGradedCardsAndRationsNewOnes() {
        val ordered = listOf(card("a", 1, null), card("b", 2, 4), card("c", 3, null), card("d", 4, null), card("e", 5, 3))
        assertEquals(listOf("a", "b", "c", "d", "e"), CardsLogic.selectDue(ordered, newRemaining = 20, limit = 10).map { it.id })
        assertEquals("only the first new card fits today", listOf("a", "b", "e"), CardsLogic.selectDue(ordered, 1, 10).map { it.id })
        assertEquals("graded reviews never use the allowance", listOf("b", "e"), CardsLogic.selectDue(ordered, 0, 10).map { it.id })
        assertEquals(listOf("a", "b"), CardsLogic.selectDue(ordered, 20, 2).map { it.id })
    }

    @Test fun statesAndAllowance() {
        assertEquals(CardState.NEW, card("x", 0, null).state)
        assertEquals(CardState.LEARNING, card("x", 0, 4, reps = 1).state)
        assertEquals(CardState.REVIEW, card("x", 0, 5, reps = 2).state)
        assertEquals(20, CardsLogic.newRemaining(0)); assertEquals(0, CardsLogic.newRemaining(25))
        val zone = ZoneId.of("Asia/Kolkata")
        val now = LocalDateTime.of(2026, 12, 11, 0, 20).atZone(zone).toInstant().toEpochMilli()
        assertEquals(LocalDateTime.of(2026, 12, 11, 0, 0).atZone(zone).toInstant().toEpochMilli(), CardsLogic.localMidnight(now, zone))
    }

    @Test fun statsCountTagsOncePerCard() {
        val stats = CardsLogic.stats(
            listOf(listOf("hung_piece", "hung_piece", "positional") to "opening", listOf("positional") to "endgame", listOf("unknown_tag") to "endgame"),
            dueCount = 2, newRemaining = 18,
        )
        assertEquals(3, stats.total); assertEquals(2, stats.due); assertEquals(18, stats.newRemaining)
        assertEquals(1, stats.byTag["hung_piece"]); assertEquals(2, stats.byTag["positional"]); assertFalse("unknown_tag" in stats.byTag)
        assertEquals(Codes.THEME_TAGS, stats.byTag.keys.toList())
        assertEquals(mapOf("opening" to 1, "middlegame" to 0, "endgame" to 2), stats.byPhase)
        assertEquals("positional", stats.recurringPattern)
        assertNull(CardsLogic.stats(emptyList(), 0, 20).recurringPattern)
        assertEquals("ties go to the alphabetically first tag", "hung_piece",
            CardsLogic.stats(listOf(listOf("positional", "hung_piece") to "opening"), 1, 20).recurringPattern)
    }

    @Test fun cardRowsRoundTrip() {
        val source = CardSource("fen", "g1f3", listOf("g1f3", "b1c3"), "f2f3", listOf("positional"), "middlegame", "g1", 12)
        val columns = listOf("id", "fen", "best_uci", "accepted_json", "played_uci", "tags_json", "phase", "game_id", "ply", "created_at", "due_at")
        val values = columns.zip(CardsSql.insertArgs("c1", source, 500L).toList()).toMap() +
            mapOf("interval_days" to 0L, "ease" to 2.5, "reps" to 0L, "lapses" to 0L, "last_quality" to null)
        val card = CardsSql.card(MapRow(values))
        assertEquals(source, card.source)
        assertEquals(CardSchedule(500L, 0, 2.5, 0, 0, null), card.schedule)
        assertEquals("[\"g1f3\",\"b1c3\"]", values["accepted_json"])
    }
}

class NarrationCacheTest {
    private class MapStore : NarrationCacheStore {
        val rows = LinkedHashMap<String, NarrationEntry>(); var reads = 0
        override fun get(key: String) = rows[key].also { reads++ }
        override fun put(key: String, entry: NarrationEntry) { rows[key] = entry }
    }

    private fun entry(n: Int) = NarrationEntry("text $n", "template", "[]", "{}")

    @Test fun memoryInFrontOfTheTable() {
        val store = MapStore()
        val cache = NarrationCache(store, capacity = 2)
        cache.put("a", entry(1)); cache.put("b", entry(2))
        assertSame(store.rows["a"], cache.get("a"))
        assertEquals("memory hits do not read the table", 0, store.reads)
        cache.put("c", entry(3)) // evicts "a", the oldest insertion, even though it was just read (desktop Map order)
        assertEquals(entry(1), cache.get("a"))
        assertEquals("a restart-style miss reads through", 1, store.reads)
        assertNull(cache.get("zzz"))
        assertTrue(store.rows.keys.containsAll(listOf("a", "b", "c")))
    }
}
