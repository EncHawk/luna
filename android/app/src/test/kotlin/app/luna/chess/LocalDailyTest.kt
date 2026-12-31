package app.luna.chess

import android.Manifest
import android.app.ActivityManager
import android.app.Application
import android.app.NotificationManager
import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.database.sqlite.SQLiteDatabase
import app.luna.chess.core.DailyPhase
import app.luna.chess.core.DailyPuzzles
import app.luna.chess.core.GameSite
import app.luna.chess.core.PuzzleReason
import app.luna.chess.core.ReviewOptions
import app.luna.chess.core.ReviewStatus
import app.luna.chess.core.fake.FakeSettingsStore
import app.luna.chess.core.model.ThemeTag
import app.luna.chess.data.LunaData
import app.luna.chess.data.db.LunaDatabase
import app.luna.chess.data.db.Migrations
import app.luna.chess.data.db.SqlScript
import app.luna.chess.data.db.queryRow
import app.luna.chess.data.db.queryRows
import app.luna.chess.data.db.write
import app.luna.chess.data.store.SqliteAnalysisCache
import app.luna.chess.data.store.SqliteCardsStore
import app.luna.chess.data.store.SqliteDailyStore
import app.luna.chess.services.AndroidDailyHost
import app.luna.chess.services.DailyFeed
import app.luna.chess.services.DailyHost
import app.luna.chess.services.DailyJobService
import app.luna.chess.services.LocalDaily
import app.luna.chess.services.LocalDeck
import app.luna.chess.services.LocalReviews
import app.luna.chess.services.OnlineGames
import app.luna.chess.services.SiteException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.IOException
import java.net.UnknownHostException
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicInteger

/** The daily puzzles over real SQLite, with scripted sites, searches and clock. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LocalDailyTest {
    private val zone = ZoneId.of("Europe/Berlin")
    private val hour = 3_600_000L
    private val day = 24 * hour
    @Volatile private var clock = LocalDateTime.parse("2026-03-10T09:00").atZone(zone).toInstant().toEpochMilli()
    private val sites = FakeSites().apply { accounts += mapOf("anna" to "Anna", "bea" to "Bea") }
    private val searches = ScriptedSearches()
    private val processes = ArrayList<Process>()

    private class Host : DailyHost {
        @Volatile var scheduled = false
        val ready = ArrayList<Int>()
        @Volatile var hot = false
        override fun keepScheduled(on: Boolean) { scheduled = on }
        override fun puzzlesReady(count: Int) { ready += count }
        override val tooHot get() = hot
    }

    private inner class Process {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val data = LunaData(RuntimeEnvironment.getApplication(), "daily.db")
        val db: SQLiteDatabase = data.database.writableDatabase
        val cards = SqliteCardsStore(db, { zone })
        val store = SqliteDailyStore(db, cards)
        val host = Host()
        val scans = AtomicInteger()
        var onScan: () -> Unit = {}
        val online = OnlineGames(Dispatchers.IO, sites::fetch)
        val settings = FakeSettingsStore()
        val reviews = LocalReviews({ data.games }, { data.reviews }, searches, online, settings, scope, Dispatchers.IO)
        val deck = LocalDeck({ cards }, reviews, searches, scope, Dispatchers.IO) { clock }
        val daily = LocalDaily({ store }, { cards }, reviews, deck, searches, DailyFeed(online), settings, host, scope, Dispatchers.IO, { scans.incrementAndGet(); onScan() }, { clock }, { zone })
        fun count(sql: String) = db.queryRow("SELECT COUNT(*) AS n FROM $sql") { it.int("n") }!!
        suspend fun follow(name: String = "anna", site: GameSite = GameSite.LICHESS) { daily.follow(site, name); idle() }
        /** Until the sync that following starts is over and stored. */
        suspend fun idle() { daily.state.first { s -> s.phase == DailyPhase.IDLE && s.players.isNotEmpty() && s.players.all { it.lastSyncMillis != null || it.error != null } && store.pending().isEmpty() } ; daily.syncIfDue() }
        suspend fun kill() { scope.coroutineContext.job.cancel(); scope.coroutineContext.job.join(); data.close() }
        init { processes += this }
    }

    @Before fun clean() { RuntimeEnvironment.getApplication().deleteDatabase("daily.db") }
    @After fun close() { runBlocking { processes.forEach { it.kill() } } }
    private fun test(body: suspend () -> Unit) = runBlocking { withTimeout(60_000) { body() } }

    // White goes wrong with 4. Nxe5 (ply 7); Black, the opponent, with 5...Qxg2 (ply 10).
    private val trap = "1. e4 e5 2. Nf3 Nc6 3. Bc4 Nd4 4. Nxe5 Qg5 5. Nxf7 Qxg2 6. Rf1 a6 *"
    // White goes wrong with 5. a3 (ply 9).
    private val slow = "1. d4 d5 2. c4 e6 3. Nc3 Nf6 4. Bg5 Be7 5. a3 h6 6. Bh4 O-O *"
    private val calm = "1. c4 c5 2. Nc3 Nc6 3. g3 g6 4. Bg2 Bg7 5. d3 d6 6. Bd2 e5 *"

    private fun script() {
        searches.game(trap, mapOf(7 to 25.0, 10 to 50.0))
        searches.best(trap, 7, "f3d4" to 50.0, "c2c3" to 40.0, "e1g1" to 38.0)
        searches.game(slow, mapOf(9 to 35.0))
        searches.best(slow, 9, "e2e3" to 50.0, "g1f3" to 49.0, "c4d5" to 40.0)
        searches.game(calm)
    }
    private fun play(id: String, moves: String, at: Long = clock - hour, white: String = "Anna", black: String = "Bea", variant: String = "standard") { sites.lichess += FakeSites.G(id, at, white, black, moves, variant) }

    @Test fun gamesBecomePuzzlesThatComeBackUntilLearned() = test {
        script(); play("g1", trap, clock - 3 * hour); play("g2", slow, clock - 2 * hour); play("g3", calm)
        val p = Process()
        p.follow(" @anna ")
        val s = p.daily.state.value
        assertEquals("Anna", s.players.single().username); assertEquals(clock, s.lastSyncMillis); assertNull(s.players.single().error)
        assertEquals(3 to 2, s.newGames to s.newPuzzles); assertEquals(listOf(2), p.host.ready); assertTrue(p.host.scheduled); assertEquals(1, p.scans.get())
        assertEquals("only the followed player's mistakes", 2, p.count("cards"))

        val first = p.daily.today()
        assertEquals("the latest game first", listOf("Anna – Bea, move 5", "Anna – Bea, move 4"), first.puzzles.map { it.card.source })
        assertTrue(first.puzzles.all { it.reason == PuzzleReason.NEW_GAME && it.solved == null })
        assertTrue(p.deck.grade(first.puzzles[0].card.id, "g1f3").correct) // within two percent of the best move
        assertFalse(p.deck.grade(first.puzzles[1].card.id, "f3e5").correct)
        val after = p.daily.today()
        assertEquals("the same set, marked", first.puzzles.map { it.card.id }, after.puzzles.map { it.card.id }); assertEquals(listOf(true, false), after.puzzles.map { it.solved })
        assertNull(after.next); p.daily.state.first { it.streakDays == 1 }
        val memory = p.daily.memory(); assertTrue(memory.first().mistakes > 0); assertTrue(memory.sumOf { it.attempts } >= 2); assertTrue(memory.any { it.correct < it.attempts })

        // A restart on the next morning, an hour earlier than yesterday.
        p.kill(); clock += day - hour
        val next = Process()
        val again = next.daily.today()
        assertEquals("both are due after a day", 2, again.puzzles.size); assertTrue(again.puzzles.all { it.reason == PuzzleReason.DUE && it.solved == null })
        for (x in again.puzzles) next.deck.grade(x.card.id, if (x.card.source.endsWith("5")) "e2e3" else "f3d4")
        assertEquals(2, next.daily.today().correct); next.daily.state.first { it.streakDays == 2 }
        clock += day
        assertEquals("the one solved twice now waits longer", listOf("Anna – Bea, move 4"), next.daily.today().puzzles.filter { it.reason == PuzzleReason.DUE }.map { it.card.source })
    }

    @Test fun aRepeatedMistakeBringsTheCardBack() = test {
        script(); play("g1", trap)
        val p = Process(); p.follow()
        val card = p.daily.today().puzzles.single().card
        p.deck.grade(card.id, "f3d4"); clock += day; p.daily.today(); p.deck.grade(card.id, "f3d4")
        val learned = p.cards.get(card.id)!!.schedule; assertEquals(6, learned.intervalDays)

        clock += day; play("g2", trap); p.daily.syncIfDue()
        assertEquals(1, p.count("cards")); assertEquals(2, p.count("daily_mistakes")); assertEquals(1, p.count("daily_mistakes WHERE repeated=1"))
        val back = p.cards.get(card.id)!!.schedule
        assertEquals(clock, back.dueAt); assertEquals(0, back.reps); assertEquals(1, back.lapses); assertTrue(back.ease < learned.ease)
        val again = p.daily.today().puzzles.single()
        assertEquals(PuzzleReason.REPEATED, again.reason); assertEquals(card.id, again.card.id)
        assertEquals(2, p.daily.memory().first { it.tag in card.tags }.mistakes)

        // A correspondence game that ended before the card was answered says nothing about what was learned since.
        sites.lichess += FakeSites.G("g0", clock - 5 * day, "Anna", "Bea", trap, endedAt = clock + hour, speed = "correspondence")
        clock += 2 * hour
        assertTrue(p.deck.grade(card.id, "f3d4").correct); assertEquals(true, p.daily.today().puzzles.single().solved)
        val before = p.cards.get(card.id)!!.schedule
        p.daily.sync()
        assertEquals(2, p.count("daily_mistakes WHERE repeated=1")); assertEquals(before, p.cards.get(card.id)!!.schedule)
    }

    @Test fun newPuzzlesJoinTheDayAtItsEnd() = test {
        script(); play("g1", trap)
        val p = Process(); p.follow()
        val morning = p.daily.today().puzzles.map { it.card.id }
        clock += 2 * hour; play("g2", slow); p.daily.sync()
        val evening = p.daily.today().puzzles.map { it.card.id }
        assertEquals(2, evening.size); assertEquals(morning, evening.take(1)); assertEquals(1 to 1, p.daily.state.value.let { it.newGames to it.newPuzzles })
        p.daily.sync(); assertEquals("nothing new", 0 to 0, p.daily.state.value.let { it.newGames to it.newPuzzles })
        assertEquals(listOf(1, 1), p.host.ready)
        // The deck's daily allowance is used up elsewhere: what could not be graded is not shown.
        repeat(20) { i ->
            p.db.execSQL("INSERT INTO cards (id,fen,best_uci,accepted_json,played_uci,tags_json,phase,created_at,due_at,last_quality) VALUES ('x$i','x$i','a','[]','a','[]','opening',0,${clock + 9 * day},4)")
            p.db.write("INSERT INTO card_log VALUES (?,?,?,?,?,?,?,?)", "l$i", "x$i", clock, "a", 1, 4, 1, 0)
        }
        assertTrue(p.daily.today().puzzles.isEmpty())
        clock += day; assertEquals(2, p.daily.today().puzzles.size)
    }

    @Test fun gamesOfTheDayArriveInTheBackgroundHourByHour() = test {
        script(); play("g1", trap)
        val p = Process(); p.follow(); p.kill()
        // Each run is a new process, as when Android starts the app only for the job.
        clock += hour; play("g2", slow, clock - 10 * 60_000)
        val second = Process(); assertFalse(second.daily.syncInBackground())
        assertEquals(2, second.count("cards")); assertEquals(listOf(1), second.host.ready); second.kill()
        clock += hour
        val third = Process(); val requests = sites.urls.size; assertFalse(third.daily.syncInBackground())
        assertTrue("looked again", sites.urls.size > requests); assertEquals("nothing twice", 2, third.count("cards")); assertTrue(third.host.ready.isEmpty())
    }

    @Test fun aSyncCutShortGoesOnFromTheSameMove() = test {
        script(); play("g1", trap)
        val p = Process()
        val reached = CompletableDeferred<Unit>()
        searches.gate = { if (it == 5) { reached.complete(Unit); awaitCancellation() } }
        p.daily.follow(GameSite.LICHESS, "anna"); reached.await()
        p.daily.stopBackground(); assertEquals("the app asked for this sync, so the job's end does not stop it", DailyPhase.ANALYSING, p.daily.state.value.phase)
        p.kill()
        // The process died: nothing was tidied up.
        val dead = LunaData(RuntimeEnvironment.getApplication(), "daily.db"); dead.database.writableDatabase.execSQL("UPDATE reviews SET status='running', finished_at=NULL"); dead.close()

        val hold = CompletableDeferred<Unit>()
        searches.gate = { if (it == 8) { hold.complete(Unit); awaitCancellation() } }
        val job = Process()
        coroutineScope {
            val left = async { job.daily.syncInBackground() }
            hold.await(); job.daily.stopBackground()
            assertTrue("work is left", left.await())
        }
        val review = job.data.reviews.get(job.data.reviews.interrupted().single())!!
        assertEquals("kept for the next run", ReviewStatus.QUEUED, review.status); assertTrue(review.plies.size in 6..8)
        val requests = sites.urls.size
        searches.gate = {}
        assertFalse(job.daily.syncInBackground())
        assertEquals("not fetched again", requests, sites.urls.size); assertEquals(1, job.count("games")); assertEquals(1, job.count("cards")); assertEquals(1, job.count("reviews"))
        assertEquals("every position of the game was searched once", 13, searches.searched.count { it.startsWith("12/1") })
        assertEquals(1 to 1, job.daily.state.value.let { it.newGames to it.newPuzzles })
        assertEquals("still known as the sync's own", 1, job.count("reviews JOIN daily_games ON daily_games.review_id=reviews.id"))
    }

    @Test fun twoCallsMakeOneSync() = test {
        script(); play("g1", trap)
        val p = Process(); p.follow()
        val before = sites.urls.size; clock += day; play("g2", slow)
        coroutineScope { repeat(4) { async { p.daily.sync() }; async { p.daily.syncIfDue() } } }
        assertEquals("the late correspondence games and the new ones, once", 2, sites.urls.size - before)
        assertEquals(2, p.count("games")); assertEquals(2, p.count("cards"))
        val quiet = sites.urls.size; p.daily.syncIfDue(); assertEquals("not due", quiet, sites.urls.size)
    }

    @Test fun noGameIsLostWhenThereAreMoreThanFit() = test {
        val start = clock - 60 * day
        repeat(15) { play("a%06d".format(it), calm, start + it) }
        val p = Process(); p.follow()
        assertEquals("the first time only the latest", 10, p.count("games"))
        repeat(45) { play("b%06d".format(it), calm, start + 100 + it) }
        clock += day; p.daily.sync(); assertEquals(30, p.count("games"))
        assertEquals("newest first", 1, p.count("daily_games WHERE source_id='b000044'")); assertEquals(0, p.count("daily_games WHERE source_id='b000000'"))
        repeat(3) { play("c%06d".format(it), calm, start + 1000 + it) }
        clock += day; p.daily.sync(); assertEquals(50, p.count("games")); assertEquals(3, p.count("daily_games WHERE source_id LIKE 'c%'"))
        clock += day; p.daily.sync(); assertEquals(58, p.count("games")); assertEquals(45, p.count("daily_games WHERE source_id LIKE 'b%'"))
        assertNull(p.store.players().single().cursor.backlogTo)
        clock += day; p.daily.sync(); assertEquals(58, p.count("games")); assertEquals(58, p.count("daily_games WHERE state='done'"))
    }

    @Test fun gamesNotWorthAnalysingAndBrokenOnes() = test {
        script()
        play("v1", trap, variant = "Atomic"); play("s1", "1. e4 e5 *"); play("n1", trap, black = "?"); play("u1", "1. e4 e5 2. Ke3 *"); play("bad", calm, clock - 2 * hour); play("g1", trap, clock - 3 * hour)
        searches.breaksOn = app.luna.chess.coach.pgn.Pgn.parsePgnText(calm).single().plies[6].fenAfter.split(" ").take(4).joinToString(" ")
        val p = Process(); p.daily.follow(GameSite.LICHESS, "anna")
        p.daily.state.first { it.newGames == 1 && it.phase == DailyPhase.IDLE }
        val notes = p.db.queryRows("SELECT source_id, note FROM daily_games WHERE state='skipped'") { it.string("source_id") to it.string("note") }.toMap()
        assertEquals(mapOf("v1" to "variant", "s1" to "short", "n1" to "no opponent", "u1" to "unreadable"), notes)
        assertEquals("one bad game does not stop the rest", 1, p.count("cards")); assertEquals(listOf("bad"), p.store.pending().map { it.sourceId })
        while (p.store.pending().isNotEmpty()) p.daily.syncIfDue()
        assertEquals("given up after three tries", 1, p.count("daily_games WHERE state='failed' AND attempts=3"))
        val searched = searches.searched.size; p.daily.syncIfDue(); assertEquals(searched, searches.searched.size)
    }

    @Test fun onlyMistakesWithAnAnswerBecomePuzzles() = test {
        // The same mistakes, but one where three moves are as good, one when already lost, one when still winning.
        searches.game(trap, mapOf(7 to 25.0)); searches.best(trap, 7, "f3d4" to 50.0, "c2c3" to 48.0, "e1g1" to 46.0)
        searches.game(slow, mapOf(2 to 15.0, 9 to 0.0)); searches.game(calm, mapOf(2 to 99.0, 9 to 85.0))
        play("g1", trap); play("g2", slow); play("g3", calm)
        val p = Process(); p.follow()
        assertEquals(0, p.count("cards")); assertEquals("a real mistake is still remembered", 1, p.count("daily_mistakes")); assertTrue(p.host.ready.isEmpty())
        assertEquals(1, p.daily.memory().first().mistakes); assertTrue(p.daily.today().puzzles.isEmpty())
    }

    @Test fun aBusySiteIsLeftAlone() = test {
        script(); play("g1", trap); play("g2", slow, white = "Bea", black = "Cat")
        sites.accounts["cat"] = "Cat"
        val p = Process(); p.follow("anna"); p.follow("bea")
        clock += day; play("g3", calm)
        sites.fail = { SiteException(429, "slow", 5 * 60_000L) }
        val requests = sites.urls.size
        p.daily.syncIfDue(); assertEquals("the other player is not tried", requests + 1, sites.urls.size)
        p.daily.sync(); p.daily.syncIfDue()
        assertEquals("not asked before the pause is over", requests + 1, sites.urls.size)
        assertTrue(p.daily.state.value.players.all { it.error!!.startsWith("Lichess asks for a pause") })
        assertTrue(runCatching { p.daily.follow(GameSite.LICHESS, "cat") }.exceptionOrNull()!!.message!!.startsWith("Lichess asks for a pause"))
        assertEquals(requests + 1, sites.urls.size)
        clock += 6 * 60_000; sites.fail = { null }; p.daily.sync()
        assertTrue(p.daily.state.value.players.all { it.error == null && it.lastSyncMillis == clock }); assertEquals(3, p.count("games"))
    }

    @Test fun noNetworkAndAVanishedAccount() = test {
        script(); play("g1", trap)
        val p = Process()
        sites.fail = { IOException("No internet connection", UnknownHostException("x")) }
        assertEquals("No internet connection", runCatching { p.daily.follow(GameSite.LICHESS, "anna") }.exceptionOrNull()?.message)
        assertTrue(p.store.players().isEmpty()); assertFalse(p.host.scheduled)
        sites.fail = { if ("/games/" in it) IOException("No internet connection", UnknownHostException("x")) else null }
        p.follow(); assertEquals("No internet connection", p.daily.state.value.players.single().error); assertNull(p.daily.state.value.lastSyncMillis)
        sites.fail = { SiteException(404, "gone") }; p.daily.syncIfDue()
        assertEquals("Lichess no longer has a player with that name.", p.daily.state.value.players.single().error)
        sites.fail = { null }; val requests = sites.urls.size; p.daily.syncIfDue(); assertEquals("asking again today is pointless", requests, sites.urls.size)
        p.daily.sync(); assertEquals("but the player may", 1, p.count("cards")); assertNull(p.daily.state.value.players.single().error)
    }

    @Test fun onlyTheNewestAutomaticReviewsAreKept() = test {
        script(); val start = clock - 60 * day
        repeat(10) { play("oldgame$it", if (it == 3) trap else calm, start + it) }
        val p = Process()
        // A review the user made before is reused, so it is not the sync's to delete.
        p.reviews.save(p.online.lichess("Anna", 50, null)).also { all ->
            val mine = all.first { g -> p.db.queryRow("SELECT source_id AS s FROM games WHERE id=?", arrayOf(g.id)) { it.string("s") } == "oldgame5" }
            p.reviews.review(p.reviews.startReview(mine.id, ReviewOptions(16, 1))).last()
        }
        p.follow()
        fun gameOf(source: String) = p.db.queryRow("SELECT game_id FROM daily_games WHERE source_id=?", arrayOf(source)) { it.string("game_id") }!!
        fun reviewsOf(source: String) = p.db.queryRows("SELECT id, depth FROM reviews WHERE game_id=?", arrayOf(gameOf(source))) { it.string("id") to it.int("depth") }
        assertEquals(10, p.count("reviews")); assertEquals("all but the user's", 9, p.count("daily_games WHERE review_id IS NOT NULL"))
        val open = reviewsOf("oldgame1").single().first; p.reviews.review(open).last() // a screen shows it
        val deeper = p.reviews.startReview(gameOf("oldgame2"), ReviewOptions(16, 1)).also { p.reviews.review(it).last() }

        repeat(40) { play("newgam%02d".format(it), calm, start + 1000 + it) }
        val scanned = ArrayList<Int>(); p.onScan = { scanned += p.count("reviews") }
        repeat(2) { clock += day; p.daily.sync() }
        assertEquals("the scan still sees every review", listOf(31, 51), scanned)
        assertEquals(40, p.count("daily_games WHERE review_id IS NOT NULL AND source_id LIKE 'newgam%'"))
        assertEquals("the user's, the deeper one, the open one", 43, p.count("reviews"))
        assertEquals(43 * 12, p.count("review_plies"))
        assertEquals(listOf(16), reviewsOf("oldgame5").map { it.second }); assertEquals(listOf(deeper to 16), reviewsOf("oldgame2")); assertEquals(listOf(open), reviewsOf("oldgame1").map { it.first })
        assertEquals("games, cards and mistakes stay", listOf(50, 1, 1), listOf("games", "cards", "daily_mistakes").map(p::count))
        val listed = p.reviews.games.value.associateBy { it.id }
        assertNull(listed.getValue(gameOf("oldgame3")).reviewId); assertEquals(deeper, listed.getValue(gameOf("oldgame2")).reviewId)
        for (g in listed.values) g.reviewId?.let { assertNotNull(p.reviews.getReview(it)) }

        // The old game opens as before: it is reviewed again, and that review is the user's.
        val again = p.reviews.startReview(gameOf("oldgame3"), ReviewOptions(12, 1)); assertEquals(ReviewStatus.DONE, p.reviews.review(again).last().status)
        assertEquals("From the puzzle's own game", 1, p.daily.today().puzzles.size)
        p.kill(); clock += day
        val next = Process(); next.daily.sync()
        assertEquals("no screen has it open any more", 0, next.count("reviews WHERE id='$open'")); assertEquals(1, next.count("reviews WHERE id='$again'"))
        assertEquals(43, next.count("reviews"))
    }

    /** With real Stockfish (depth 12, one line) this game's review came to 191 KB of text, 328 KB on disk. */
    @Test fun theSizeOfAnAutomaticReview() = test {
        searches.pvPlies = 12
        play("g1", "1. e4 d6 2. d4 Nf6 3. Nc3 g6 4. Be3 Bg7 5. Qd2 c6 6. f3 b5 7. Nge2 Nbd7 8. Bh6 Bxh6 9. Qxh6 Bb7 10. a3 e5 11. O-O-O Qe7 12. Kb1 a6 13. Nc1 O-O-O 14. Nb3 exd4 " +
            "15. Rxd4 c5 16. Rd1 Nb6 17. g3 Kb8 18. Na5 Ba8 19. Bh3 d5 20. Qf4+ Ka7 21. Rhe1 d4 22. Nd5 Nbxd5 23. exd5 Qd6 24. Rxd4 cxd4 25. Re7+ Kb6 26. Qxd4+ Kxa5 27. b4+ Ka4 28. Qc3 Qxd5 " +
            "29. Ra7 Bb7 30. Rxb7 Qc4 31. Qxf6 Kxa3 32. Qxa6+ Kxb4 33. c3+ Kxc3 34. Qa1+ Kd2 35. Qb2+ Kd1 36. Bf1 Rd2 37. Rd7 Rxd7 38. Bxc4 bxc4 39. Qxh8 Rd3 40. Qa8 c3 *")
        val p = Process(); p.follow()
        fun bytes(table: String) = p.db.rawQuery("SELECT * FROM $table", null).use { c ->
            var n = 0L; while (c.moveToNext()) for (i in 0 until c.columnCount) n += c.getString(i)?.length ?: 0; n
        }
        val review = bytes("reviews") + bytes("review_plies"); val game = bytes("games")
        println("80 plies: review $review, game $game characters")
        assertEquals(80, p.count("review_plies")); assertTrue("$review", review in 120_000..260_000); assertTrue("$game", game < 25_000)
    }

    @Test fun aReviewThatBrokeIsNotLeftBehind() = test {
        script(); play("g1", trap); searches.down = true
        val p = Process(); p.daily.follow(GameSite.LICHESS, "anna")
        p.daily.state.first { it.players.singleOrNull()?.error?.startsWith("Stockfish could not start") == true && it.phase == DailyPhase.IDLE }
        repeat(3) { p.daily.syncIfDue() }; assertEquals(0, p.count("reviews"))
        searches.down = false; p.daily.syncIfDue()
        assertEquals(1, p.count("reviews")); assertEquals(1, p.count("reviews JOIN daily_games ON daily_games.review_id=reviews.id"))
    }

    @Test fun theSearchCacheHasThePhonesLimit() {
        val db = LunaDatabase(RuntimeEnvironment.getApplication(), "daily.db"); var at = 0L
        val cache = SqliteAnalysisCache(db.writableDatabase, limit = 500) { ++at }
        fun rows() = db.writableDatabase.queryRow("SELECT COUNT(*) AS n FROM analysis_cache") { it.int("n") }!!
        repeat(2_000) { cache.put("k$it", "f$it", "sf", 12, 1, "{}"); if (it > 510) assertTrue(rows() in 500..505) }
        assertNull(cache.find("f0", "sf", 1, 1) { it }); assertEquals("{}", cache.find("f1999", "sf", 1, 1) { it })
        val shrunk = SqliteAnalysisCache(db.writableDatabase, limit = 100) { ++at }; shrunk.put("last", "last", "sf", 12, 1, "{}")
        assertEquals("an older, larger cache is cut at the first write", 100, rows()); db.close()
    }

    @Test fun whatTheScreenReliesOn() = test {
        script(); play("g1", trap)
        val p = Process(); p.follow(); p.kill()
        repeat(20) {
            val again = Process(); val puzzles = again.daily.today().puzzles
            assertEquals("the players are there with the set", "Anna", again.daily.state.value.players.singleOrNull()?.username)
            if (it == 19) { again.deck.grade(puzzles.single().card.id, "f3d4"); assertEquals("solved at once", true, again.daily.today().puzzles.single().solved) }
            again.kill()
        }
        val q = Process(); sites.accounts["cat"] = "Cat"
        suspend fun message() = runCatching { q.daily.follow(GameSite.LICHESS, "cat") }.exceptionOrNull()!!.message!!
        for (e in listOf(IOException("failed to connect to https://lichess.org/api/user/cat"), java.net.SocketTimeoutException("x"), SiteException(500, "https://lichess.org"), SiteException(301, "x"))) {
            sites.fail = { e }
            val text = message(); assertFalse(text, "http" in text || "cat" in text || "Exception" in text); assertTrue(text, text.startsWith("Lichess "))
        }
        sites.fail = { null }; q.db.execSQL("ALTER TABLE daily_players RENAME TO gone")
        assertEquals("Luna could not save that. Try again.", message())
        assertEquals("Today's puzzles could not be read. Try again.", runCatching { q.daily.today() }.exceptionOrNull()?.message)
        q.daily.sync(); q.daily.syncIfDue() // never throw
        q.db.execSQL("ALTER TABLE gone RENAME TO daily_players")
    }

    @Test fun gamesWaitWhileStockfishIsDownOrThePhoneIsHot() = test {
        script(); play("g1", trap); searches.down = true
        val p = Process(); p.daily.follow(GameSite.LICHESS, "anna")
        p.daily.state.first { it.players.singleOrNull()?.error?.startsWith("Stockfish could not start") == true && it.phase == DailyPhase.IDLE }
        repeat(4) { p.daily.syncIfDue() }
        assertEquals("not held against the game", 0, p.store.pending().single().attempts)
        searches.down = false; p.host.hot = true; p.daily.syncIfDue(); assertEquals(0, p.count("cards"))
        p.host.hot = false; p.daily.syncIfDue()
        assertEquals(1, p.count("cards")); assertNull(p.daily.state.value.players.single().error)
    }

    @Test fun twoPlayersOnTwoSites() = test {
        script(); play("g1", trap)
        sites.chessCom += FakeSites.G("https://www.chess.com/game/live/7", clock - 40 * day, "Zed", "Bea", slow)
        sites.chessCom += FakeSites.G("https://www.chess.com/game/live/8", clock - hour, "bea", "Zed", slow)
        val p = Process(); p.follow("ANNA"); p.follow("https://www.chess.com/member/bea")
        p.follow("aNNa"); assertEquals("followed once", listOf("Anna", "Bea"), p.daily.state.value.players.map { it.username })
        assertEquals(listOf(GameSite.LICHESS, GameSite.CHESSCOM), p.daily.state.value.players.map { it.site })
        assertEquals(3, p.count("games")); assertEquals("Bea's mistake with White; the same move by an opponent is not hers", 2, p.count("cards"))
        assertTrue("a name only goes to its own site", sites.urls.none { "lichess" in it && "bea" in it.lowercase() || "chess.com" in it && "anna" in it.lowercase() })

        p.daily.unfollow(p.daily.state.value.players.first())
        assertEquals(1, p.daily.state.value.players.size); assertEquals("the puzzles stay", 2, p.count("cards")); assertTrue(p.host.scheduled)
        p.daily.unfollow(p.daily.state.value.players.first()); assertFalse(p.host.scheduled)
        clock += day; val requests = sites.urls.size; p.daily.syncIfDue(); p.daily.sync(); assertEquals(requests, sites.urls.size)
        p.follow("anna"); assertEquals("nothing twice", 3, p.count("games"))
    }

    @Test fun aGameDeletedByTheUserStaysDeleted() = test {
        script(); play("g1", trap)
        val p = Process(); p.follow()
        p.reviews.deleteGame(p.reviews.games.value.single().id); clock += day; p.daily.sync()
        assertEquals(0, p.count("games")); assertEquals("the puzzle is kept", 1, p.daily.today().puzzles.size)
    }

    @Test fun aDatabaseFromBeforeKeepsItsCards() {
        val app = RuntimeEnvironment.getApplication()
        val old = app.openOrCreateDatabase("daily.db", 0, null)
        for (file in Migrations.DESKTOP.map { it.asset } + Migrations.PHONE.first().asset) app.assets.open(file).use { it.readBytes().decodeToString() }.let(SqlScript::statements).forEach(old::execSQL)
        old.execSQL("INSERT INTO cards (id,fen,best_uci,accepted_json,played_uci,tags_json,phase,created_at,due_at,last_quality,reps) VALUES ('c1','f','a','[\"a\"]','b','[\"hung_piece\"]','opening',1,2,4,3)")
        old.execSQL("INSERT INTO card_log VALUES ('l1','c1',$clock,'a',1,4,900,0)"); old.close()
        val db = LunaDatabase(app, "daily.db")
        val store = db.writableDatabase.let { SqliteDailyStore(it, SqliteCardsStore(it)) }
        assertEquals(listOf("migrations/phone/002_daily.sql"), db.lastApplied)
        val card = store.cards().single(); assertEquals(3, card.card.schedule.reps); assertEquals(clock, card.lastGradedAt); assertNull(card.playedAt)
        assertEquals(ThemeTag.HUNG_PIECE.name.lowercase(), store.answers().single().tags.single()); assertTrue(store.players().isEmpty()); assertNull(store.lastSync())
        db.close(); LunaDatabase(app, "daily.db").apply { writableDatabase; assertTrue(lastApplied.isEmpty()); close() }
    }

    @Test fun theDailyJobIsScheduledOnlyWhileSomeoneIsFollowed() {
        val app = RuntimeEnvironment.getApplication()
        val jobs = app.getSystemService(JobScheduler::class.java)
        val host = AndroidDailyHost(app)
        host.keepScheduled(true); host.keepScheduled(true)
        val job: JobInfo = jobs.allPendingJobs.single()
        assertTrue(job.isPeriodic && job.isPersisted && job.isRequireBatteryNotLow); assertEquals(hour, job.intervalMillis)
        assertTrue("a run on time is never too early to sync", DailyPuzzles.SYNC_EVERY_MILLIS < job.intervalMillis - job.flexMillis)
        assertEquals(DailyJobService::class.java.name, job.service.className)
        // The version before asked for one run a day; the update must not keep that job.
        jobs.schedule(JobInfo.Builder(AndroidDailyHost.JOB, job.service).setPeriodic(day).build())
        host.keepScheduled(true); assertEquals(hour, jobs.allPendingJobs.single().intervalMillis)
        host.keepScheduled(false); assertTrue(jobs.allPendingJobs.isEmpty())

        val notifications = app.getSystemService(NotificationManager::class.java)
        shadowOf(notifications).setNotificationsEnabled(false); host.puzzlesReady(3); assertEquals(0, shadowOf(notifications).size())
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS); shadowOf(notifications).setNotificationsEnabled(true)
        fun process(importance: Int) = shadowOf(app.getSystemService(ActivityManager::class.java)).setProcesses(listOf(ActivityManager.RunningAppProcessInfo("luna", android.os.Process.myPid(), null).also { it.importance = importance }))
        process(ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND); host.puzzlesReady(3)
        fun note() = shadowOf(notifications).allNotifications.single()
        fun title() = note().extras.getString("android.title")
        assertEquals("3 new puzzles to solve", title()); assertEquals("no sound while the app is open", android.app.Notification.GROUP_ALERT_SUMMARY, note().groupAlertBehavior)
        process(ActivityManager.RunningAppProcessInfo.IMPORTANCE_SERVICE)
        host.puzzlesReady(1); assertEquals("not yet seen, so they add up", "4 new puzzles to solve", title()); assertEquals(android.app.Notification.GROUP_ALERT_ALL, note().groupAlertBehavior)
        assertEquals(NotificationManager.IMPORTANCE_DEFAULT, notifications.getNotificationChannel(note().channelId).importance)
        val tap = shadowOf(note().contentIntent).savedIntent
        assertEquals(MainActivity.PUZZLES, tap.action); assertEquals(MainActivity::class.java.name, tap.component!!.className)
        notifications.cancel(AndroidDailyHost.NOTE); host.puzzlesReady(1); assertEquals("1 new puzzle to solve", title())
    }
}

/** The job inside the real application, which it may be the only reason to start. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DailyJobServiceTest {
    @Test fun withNobodyToFollowTheJobEndsAtOnce() {
        val service = Robolectric.buildService(DailyJobService::class.java).create().get()
        assertNotNull((service.application as LunaApplication).daily)
        val params = org.robolectric.util.ReflectionHelpers.callConstructor(android.app.job.JobParameters::class.java)
        assertTrue(service.onStartJob(params))
        val end = System.currentTimeMillis() + 15_000
        while (!shadowOf(service).isJobFinished && System.currentTimeMillis() < end) Thread.sleep(20)
        assertTrue(shadowOf(service).isJobFinished); assertFalse(shadowOf(service).isRescheduleNeeded)
        assertTrue("work cut short is wanted again", service.onStopJob(params))
    }
}
