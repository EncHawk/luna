package app.luna.chess

import app.luna.chess.core.GameSite
import app.luna.chess.core.model.ThemeTag
import app.luna.chess.data.store.CardSchedule
import app.luna.chess.data.store.CardSource
import app.luna.chess.data.store.DailyAnswer
import app.luna.chess.data.store.DailyCard
import app.luna.chess.data.store.StoredCard
import app.luna.chess.services.DailyFeed
import app.luna.chess.services.DailyRules
import app.luna.chess.services.OnlineGames
import app.luna.chess.services.SiteException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.concurrent.thread

class DailyRulesTest {
    private val day = 86_400_000L
    private val now = 1_000 * day
    private fun card(id: String, dueIn: Long = 0, new: Boolean = true, tag: String = "hung_piece", playedAt: Long? = null, repeatedAt: Long? = null, gradedDaysAgo: Long? = null, interval: Int = 1, loss: Double = 20.0) =
        DailyCard(StoredCard(id, CardSource(id, "a", listOf("a"), "b", listOf(tag), "opening", null, null), 0, CardSchedule(now + dueIn, interval, 2.5, 1, 0, if (new) null else 4)),
            gradedDaysAgo?.let { now - it * day }, repeatedAt, playedAt, loss)
    private fun pick(cards: List<DailyCard>, room: Int = 12, newLeft: Int = 20, weakLeft: Int = 6, weakest: String? = null, taken: Set<String> = emptySet(), answered: Set<String> = emptySet()) =
        DailyRules.pick(cards, taken, answered, room, newLeft, weakLeft, weakest, now, now + day / 2).map { it.cardId to it.reason }

    @Test fun theOrderIsDueRepeatedNewWeak() {
        val cards = listOf(
            card("old game", playedAt = now - 9 * day), card("new small", playedAt = now, loss = 12.0), card("new big", playedAt = now, loss = 40.0),
            card("due", dueIn = -day, new = false, gradedDaysAgo = 2), card("due tonight", dueIn = day / 4, new = false, gradedDaysAgo = 1), card("due tomorrow", dueIn = day, new = false, gradedDaysAgo = 1),
            card("again", new = false, repeatedAt = now, gradedDaysAgo = 5), card("again before", new = false, dueIn = -1, repeatedAt = now - 9 * day, gradedDaysAgo = 5),
            card("by hand", tag = "positional"), card("by hand, strong theme"), card("early", dueIn = 9 * day, new = false, tag = "positional", gradedDaysAgo = 4, interval = 13),
            card("too early", dueIn = 9 * day, new = false, tag = "positional", gradedDaysAgo = 1),
        )
        assertEquals(
            listOf("due" to "DUE", "again before" to "DUE", "due tonight" to "DUE", "again" to "REPEATED", "new big" to "NEW_GAME", "new small" to "NEW_GAME", "old game" to "NEW_GAME",
                "by hand" to "WEAK_THEME", "early" to "WEAK_THEME"),
            pick(cards, weakest = "positional"),
        )
        val early = DailyRules.pick(cards, emptySet(), emptySet(), 12, 20, 6, "positional", now, now + day / 2).last()
        assertEquals("the interval shrinks to the days that really passed", 4, early.intervalDays)
        assertEquals("a chosen or answered card is not chosen again", listOf("again before", "due tonight"), pick(cards, room = 2, newLeft = 0, taken = setOf("due", "again")).map { it.first })
        assertEquals("no new cards left today", emptyList<String>(), pick(cards.filter { it.playedAt != null }, newLeft = 0).map { it.first })
        assertTrue(pick(cards, room = 0).isEmpty())
    }

    @Test fun manyDueReviewsLeavePlacesForNewGames() {
        val picks = pick((1..30).map { card("due$it", dueIn = -it * 1000L, new = false, gradedDaysAgo = 1) } + (1..9).map { card("new$it", playedAt = now) })
        assertEquals(12, picks.size); assertEquals(8, picks.count { it.second == "DUE" }); assertEquals(4, picks.count { it.second == "NEW_GAME" })
        assertEquals("the longest waiting first", "due30", picks.first().first)
    }

    @Test fun onlyWhatTheDeckWouldGradeIsShown() {
        val cards = listOf(card("a"), card("b"), card("later", dueIn = 5, new = false), card("done", dueIn = day, new = false)).associateBy { it.card.id }
        assertEquals(listOf("done", "a"), DailyRules.playable(listOf("done", "later", "a", "gone", "b"), cards, setOf("done"), now, newLeft = 1))
    }

    @Test fun memoryPutsTheWeakestThemeFirst() {
        fun answers(tag: String, vararg right: Boolean) = right.mapIndexed { i, r -> DailyAnswer("$tag$i", listOf(tag), r, i.toLong()) }
        val f = false; val t = true
        val memory = DailyRules.memory(
            List(10) { listOf("missed_tactic") } + List(8) { listOf("hung_piece") } + List(3) { listOf("positional", "hung_piece") },
            answers("missed_tactic", f, f, f, t, t, t, t, t) + answers("positional", f, f, f) + answers("missed_mate", t, t, t, t, f, f, f, f) + answers("king_exposed", t, f, t, f, t, f, t, f),
        )
        val by = memory.associateBy { it.tag }
        assertEquals(ThemeTag.HUNG_PIECE, memory.first().tag); assertEquals(11, memory.first().mistakes); assertNull("never tried", memory.first().improving)
        assertEquals(true, by.getValue(ThemeTag.MISSED_TACTIC).improving); assertEquals(false, by.getValue(ThemeTag.MISSED_MATE).improving)
        assertNull("no clear change", by.getValue(ThemeTag.KING_EXPOSED).improving); assertNull("too few answers", by.getValue(ThemeTag.POSITIONAL).improving)
        assertFalse(ThemeTag.ALLOWED_TACTIC in by)
    }

    @Test fun theStreakCountsLocalDaysAcrossAClockChange() {
        val zone = ZoneId.of("Europe/Berlin")
        fun at(s: String) = LocalDateTime.parse(s).atZone(zone).toInstant().toEpochMilli()
        // The clocks go forward on 2026-03-29, so that day has 23 hours.
        val answers = listOf("2026-03-27T23:50", "2026-03-28T00:10", "2026-03-29T23:59", "2026-03-30T00:01").map(::at)
        assertEquals(4, DailyRules.streak(answers, at("2026-03-30T12:00"), zone))
        assertEquals("yesterday still counts", 4, DailyRules.streak(answers, at("2026-03-31T23:00"), zone))
        assertEquals(0, DailyRules.streak(answers, at("2026-04-01T00:01"), zone)); assertEquals(0, DailyRules.streak(emptyList(), now, zone))
        assertEquals("the same instants are other days elsewhere", 1, DailyRules.streak(answers, at("2026-03-30T12:00"), ZoneId.of("America/New_York")))
    }

    @Test fun aLapseIsDueAtOnce() {
        val s = DailyRules.lapse(CardSchedule(now + 30 * day, 30, 2.5, 4, 1, 5), now)
        assertEquals(CardSchedule(now, 1, s.ease, 0, 2, 1), s); assertEquals(1.96, s.ease, 1e-9)
    }

    @Test fun dueForASync() {
        val h = 3_600_000L
        assertTrue(DailyRules.isDue(null, null, null, now)); assertFalse(DailyRules.isDue(now - 39 * 60_000, null, null, now)); assertTrue(DailyRules.isDue(now - 40 * 60_000, null, null, now))
        assertTrue("the clock was set back", DailyRules.isDue(now + h, null, null, now))
        assertFalse(DailyRules.isDue(null, now + 1, null, now)); assertFalse(DailyRules.isDue(null, null, now + 1, now))
    }
}

class DailyFeedTest {
    private val sites = FakeSites()
    private val feed = DailyFeed(OnlineGames(Dispatchers.Unconfined, sites::fetch))
    private fun feed(body: String) = DailyFeed(OnlineGames(Dispatchers.Unconfined) { _, _ -> body })

    @Test fun namesAndProfileLinks() {
        val li = GameSite.LICHESS; val cc = GameSite.CHESSCOM
        for (text in listOf("Anna_1", " Anna_1 ", "@Anna_1", "\u200BAnna_1\n", "https://lichess.org/@/Anna_1", "lichess.org/@/Anna_1/all?page=2", "https://lichess.org/@/Anna_1/")) assertEquals(text, li to "Anna_1", DailyFeed.parse(li, text))
        for (text in listOf("https://www.chess.com/member/Anna-1", "chess.com/member/Anna-1/", "https://www.chess.com/de/member/Anna-1?x=1", "https://www.chess.com/games/archive/Anna-1")) assertEquals("the link decides", cc to "Anna-1", DailyFeed.parse(li, text))
        for (bad in listOf("", "  ", "two names", "a/b", "https://lichess.org/abcdEFGH", "https://www.chess.com/play", "https://evil.example/@/anna", "anna?x=1")) {
            assertThrows(bad, IllegalArgumentException::class.java) { DailyFeed.parse(li, bad) }
        }
    }

    @Test fun accounts() = runBlocking<Unit> {
        sites.accounts += mapOf("anna" to "Anna", "bea" to "Bea")
        assertEquals("Anna", feed.account(GameSite.LICHESS, "ANNA")); assertEquals("Bea", feed.account(GameSite.CHESSCOM, "BEA"))
        assertEquals("https://api.chess.com/pub/player/bea", sites.urls.last())
        val missing = assertThrows(IllegalArgumentException::class.java) { runBlocking { feed.account(GameSite.LICHESS, "nobody") } }
        assertEquals("Lichess has no player with that name", missing.message)
        assertThrows(IllegalArgumentException::class.java) { runBlocking { feed("""{"username":"anna","disabled":true}""").account(GameSite.LICHESS, "anna") } }
        assertThrows(IllegalArgumentException::class.java) { runBlocking { feed("""{"username":"anna","status":"closed:fair_play_violations"}""").account(GameSite.CHESSCOM, "anna") } }
        assertThrows(IOException::class.java) { runBlocking { feed("<html>").account(GameSite.CHESSCOM, "anna") } }
    }

    @Test fun lichessPagesPastGamesAlreadySeen() = runBlocking<Unit> {
        val base = 1_700_000_000_000
        repeat(120) { sites.lichess += FakeSites.G("g%06d".format(it), base + it, "Anna", "Bea", "1. e4 *") }
        val seen = (30..119).mapTo(HashSet()) { "g%06d".format(it) }
        val found = feed.games(GameSite.LICHESS, "anna", base, null, 5, seen)
        assertEquals(listOf(29, 28, 27, 26, 25).map { "g%06d".format(it) }, found.games.map { it.sourceId })
        assertTrue(found.more); assertEquals(base + 25, found.oldest); assertEquals(base + 119, found.newest)
        val rest = feed.games(GameSite.LICHESS, "anna", base, found.oldest, 50, seen + found.games.map { it.sourceId })
        assertEquals(25, rest.games.size); assertFalse(rest.more)
        assertTrue(sites.urls.all { "since=$base" in it && "pgnInJson=true" in it })
    }

    @Test fun lichessKeepsTheGoodLines() = runBlocking<Unit> {
        val good = """{"id":"abcdEFGH","variant":"standard","createdAt":1700000000000,"lastMoveAt":1700000600000,"players":{"white":{"user":{"name":"Anna"}},"black":{"aiLevel":3}},"pgn":"1. e4 *"}"""
        val games = feed("$good\n{\"id\":\n\n").games(GameSite.LICHESS, "anna", null, null, 5, emptySet()).games
        assertEquals("Stockfish level 3", games.single().black); assertEquals(1700000600000, games.single().endedAt)
        assertTrue(feed("").games(GameSite.LICHESS, "anna", 1, null, 5, emptySet()).games.isEmpty())
        assertThrows(IOException::class.java) { runBlocking { feed("<html>oops</html>").games(GameSite.LICHESS, "anna", null, null, 5, emptySet()) } }
    }

    @Test fun chessComTakesTheNewestOfABigMonth() = runBlocking<Unit> {
        val march = LocalDateTime.parse("2026-03-01T12:00").atZone(ZoneId.of("UTC")).toInstant().toEpochMilli()
        val january = LocalDateTime.parse("2026-01-05T12:00").atZone(ZoneId.of("UTC")).toInstant().toEpochMilli()
        repeat(300) { sites.chessCom += FakeSites.G("https://www.chess.com/game/live/$it", march + it * 1000L, "anna", "x\"}]{\\", "1. e4 *") }
        sites.chessCom += FakeSites.G("https://www.chess.com/game/live/old", january, "anna", "bea", "1. e4 *")
        val first = feed.games(GameSite.CHESSCOM, "Anna", null, null, 10, emptySet())
        assertEquals((299 downTo 290).map { "https://www.chess.com/game/live/$it" }, first.games.map { it.sourceId }); assertTrue(first.more)
        assertEquals("one month was enough", 2, sites.urls.size)
        val all = feed.games(GameSite.CHESSCOM, "Anna", january, null, 1000, emptySet())
        assertEquals(301, all.games.size); assertFalse(all.more); assertEquals(january, all.oldest)
        sites.urls.clear(); feed.games(GameSite.CHESSCOM, "Anna", march + 299_000, null, 10, emptySet())
        assertEquals("older months are not asked for", 2, sites.urls.size)
        assertThrows(IllegalArgumentException::class.java) { DailyFeed.split("""{"games":[{"a":1},{"b":""") }
    }

    @Test fun aSiteThatAsksForAPause() {
        val server = ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) {
            while (true) runCatching { server.accept() }.getOrElse { return@thread }.use { c ->
                val path = c.getInputStream().bufferedReader().let { r -> r.readLine().also { while (r.readLine().isNotEmpty()) Unit } }.split(' ')[1]
                val answer = when (path) {
                    "/seconds" -> "429 Slow\r\nRetry-After: 300\r\nContent-Length: 0\r\n\r\n"
                    "/nothing" -> "429 Slow\r\nContent-Length: 0\r\n\r\n"
                    "/big" -> "200 OK\r\nContent-Length: 3000000\r\n\r\n" + "a".repeat(3_000_000)
                    else -> "404 Gone\r\nContent-Length: 0\r\n\r\n"
                }
                c.getOutputStream().apply { write("HTTP/1.1 $answer".toByteArray()); flush() }
            }
        }
        try {
            val url = "http://127.0.0.1:${server.localPort}"
            assertEquals(300_000L, assertThrows(SiteException::class.java) { OnlineGames.httpText("$url/seconds", "*/*") }.retryAfterMillis)
            assertEquals(60_000L, assertThrows(SiteException::class.java) { OnlineGames.httpText("$url/nothing", "*/*") }.retryAfterMillis)
            assertEquals(404, assertThrows(SiteException::class.java) { OnlineGames.httpText("$url/else", "*/*") }.code)
            assertEquals(3_000_000, OnlineGames.httpText("$url/big", "*/*").length)
        } finally { server.close() }
    }
}
