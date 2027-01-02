package app.luna.chess

import android.app.Application
import app.luna.chess.coach.luna.LunaRuntime
import app.luna.chess.core.GameSource
import app.luna.chess.core.LunaEvent
import app.luna.chess.core.LunaMessage
import app.luna.chess.core.LunaRequest
import app.luna.chess.core.LunaState
import app.luna.chess.core.LunaStatus
import app.luna.chess.core.ReviewOptions
import app.luna.chess.core.ReviewStatus
import app.luna.chess.core.SocraticSource
import app.luna.chess.core.fake.FakeSettingsStore
import app.luna.chess.core.model.Side
import app.luna.chess.data.LunaData
import app.luna.chess.data.json.Json
import app.luna.chess.data.store.Codes
import app.luna.chess.engine.analysis.AnalysisCache
import app.luna.chess.engine.analysis.Analyzer
import app.luna.chess.engine.uci.EnginePool
import app.luna.chess.engine.uci.FakeUciTransport
import app.luna.chess.engine.uci.UciOptions
import app.luna.chess.engine.uci.UciProcess
import app.luna.chess.services.EngineSearches
import app.luna.chess.services.LocalDeck
import app.luna.chess.services.LocalLunaCoach
import app.luna.chess.services.LocalReviews
import app.luna.chess.services.LocalSocratic
import app.luna.chess.services.OnlineGames
import app.luna.chess.services.StoredEngineCache
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.util.Collections

/** The app's real services over real SQLite and the scripted engine, compared with recordings of the desktop. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ServicesTest {
    private val io = Dispatchers.IO
    private val scopes = ArrayList<CoroutineScope>()
    private val datas = ArrayList<LunaData>()
    private val settings = FakeSettingsStore()

    /** Everything one app process holds; a second one over the same database is a restart. */
    private inner class Process(mode: String, val log: MutableList<String> = Collections.synchronizedList(ArrayList())) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default).also { scopes += it }
        val data = LunaData(RuntimeEnvironment.getApplication(), "services.db").also { datas += it }
        val analyzer = Analyzer(EnginePool(listOf(UciProcess({ FakeUciTransport(mode, log) }, UciOptions(hashMb = 32)))).also { runBlocking { it.start() } }, AnalysisCache(StoredEngineCache(data.analysisCache)))
        val searches = EngineSearches({ analyzer }, io)
        val reviews = LocalReviews({ data.games }, { data.reviews }, searches, OnlineGames(io) { _, _ -> error("no network in tests") }, settings, scope, io)
        val deck = LocalDeck({ data.cards }, reviews, searches, scope, io)
        val socratic = LocalSocratic(searches, reviews, deck, settings)
        fun kill() { scope.cancel(); data.close() }
    }

    @Before fun clean() { RuntimeEnvironment.getApplication().deleteDatabase("services.db") }
    @After fun close() { scopes.forEach { it.cancel() }; datas.forEach { it.close() } }

    private fun test(body: suspend () -> Unit) = runBlocking { withTimeout(30_000) { body() } }
    private fun parity(name: String): Map<*, *> = Json.parse(File("../parity/$name").readText()) as Map<*, *>
    @Suppress("UNCHECKED_CAST") private fun Any?.o() = this as Map<String, Any?>
    @Suppress("UNCHECKED_CAST") private fun Any?.l() = this as List<Any?>
    /** Numbers compare by value (65 and 65.0), and the recording writes some absent fields as null. */
    private fun plain(v: Any?): Any? = when (v) {
        is Number -> v.toDouble(); is Map<*, *> -> v.filterValues { it != null }.mapValues { plain(it.value) }; is List<*> -> v.map(::plain); else -> v
    }

    @Test fun reviewsMatchTheDesktopAndSurviveARestart() = test {
        for (run in parity("review.json")["runs"].l().map { it.o() }) {
            clean()
            val p = Process("evidence")
            val game = p.reviews.importPgn(run["pgn"] as String, null).single()
            assertEquals("the same game is not stored twice", game.id, p.reviews.importPgn(run["pgn"] as String, null).single().id)
            val options = run["options"].o()
            val id = p.reviews.startReview(game.id, ReviewOptions((options["depth"] as Number).toInt(), (options["multipv"] as Number).toInt()))
            val live = p.reviews.review(id).last()
            assertEquals(live.error, ReviewStatus.DONE, live.status)
            val done = run["events"].l().map { it.o() }.last { it["event"] == "done" }["data"].o()
            p.data.reviews.get(id)!!.plies.zip(done["plies"].l()).forEach { (mine, theirs) -> assertEquals(plain(theirs), plain(Json.parse(mine.plyJson))) }
            assertEquals(done["plies"].l().size, live.plies.size)
            assertEquals((done["accuracy"].o()["white"] as Number).toDouble(), live.accuracyWhite!!, 1e-9)
            assertEquals((done["accuracy"].o()["black"] as Number).toDouble(), live.accuracyBlack!!, 1e-9)
            p.kill()

            val again = Process("evidence")
            val stored = again.reviews.getReview(id)!!
            assertEquals("read back from the database", live.plies, stored.plies)
            assertEquals(live.startLines, stored.startLines)
            assertEquals("a finished review is reused", id, again.reviews.startReview(game.id, ReviewOptions(10, 2)))
            assertTrue("nothing is searched again", again.log.none { it.startsWith("go") })
            again.kill()
        }
    }

    @Test fun aPlayedGameIsOneEntryThatGrowsUntilItIsReviewed() = test {
        fun pgn(moves: String, result: String = "*") = "[Event \"Knightly Play\"]\n[Date \"2026.12.31\"]\n[White \"You\"]\n[Black \"Maia 1100\"]\n[Result \"$result\"]\n\n$moves $result"
        val p = Process("evidence")
        val pasted = p.reviews.importPgn("1. d4 d5 *", null).single()
        val first = p.reviews.savePlayed(null, pgn("1. e4 e5"), Side.WHITE)
        val twin = p.reviews.savePlayed(null, pgn("1. e4 e5"), Side.WHITE)
        assertNotEquals("the same moves on the same day are still two games", first.id, twin.id)
        assertEquals(first.id, p.reviews.savePlayed(first.id, pgn("1. e4 e5 2. Nf3 Nc6"), Side.WHITE).id)
        assertEquals(listOf(twin.id to 2, first.id to 4, pasted.id to 2), p.reviews.games.value.map { it.id to it.plyCount })
        assertEquals(listOf(GameSource.LOCAL, GameSource.LOCAL, GameSource.PGN), p.reviews.games.value.map { it.source })

        val review = p.reviews.startReview(first.id, ReviewOptions(12, 3)); p.reviews.review(review).last()
        p.reviews.savePlayed(first.id, pgn("1. e4 e5 2. Nf3 Nc6", "0-1"), Side.WHITE)
        val ended = p.reviews.games.value.first { it.id == first.id }
        assertEquals("resigning keeps the review", "0-1" to review, ended.result to ended.reviewId)
        val on = p.reviews.savePlayed(first.id, pgn("1. e4 e5 2. Nf3 Nc6 3. Bb5"), Side.WHITE)
        assertNotEquals("other moves than the reviewed ones are a new game", first.id, on.id)
        assertEquals(4, p.reviews.game(first.id)!!.plies.size); assertNotNull(p.reviews.getReview(review))

        p.reviews.deleteGame(on.id)
        assertNotEquals("a deleted game that goes on is stored again", on.id, p.reviews.savePlayed(on.id, pgn("1. e4 e5 2. Nf3 Nc6 3. Bb5 a6"), Side.WHITE).id)
        val before = p.reviews.games.value.toSet(); p.kill()
        val again = Process("evidence")
        val old = again.reviews.importPgn(pgn("1. c4 c5"), Side.WHITE).single()
        assertEquals("the list from the database is the same", before, again.reviews.games.value.filter { it.id != old.id }.toSet())
        assertEquals("a game played before 0.9.2 was stored as pasted", GameSource.LOCAL, again.reviews.games.value.first { it.id == old.id }.source)
        again.kill()
    }

    @Test fun anInterruptedReviewGoesOnFromTheLastStoredMove() = test {
        val first = Process("evidence")
        val game = first.reviews.importPgn("1. e4 e5 2. Nf3 Nc6 3. Bb5 a6 *", Side.WHITE).single()
        val id = first.reviews.startReview(game.id, ReviewOptions(12, 3))
        first.reviews.review(id).last()
        // As the database looks when the process dies after two moves.
        val db = first.data.database.writableDatabase
        db.execSQL("DELETE FROM review_plies WHERE ply > 2"); db.execSQL("DELETE FROM analysis_cache")
        db.execSQL("UPDATE reviews SET status='running', progress_done=2, finished_at=NULL")
        first.kill()

        val second = Process("evidence")
        val steps = second.reviews.review(id).toList()
        assertTrue(steps.first().plies.size >= 2)
        assertEquals(ReviewStatus.DONE, steps.last().status); assertEquals(6, steps.last().plies.size)
        assertEquals("only the four open positions are searched", 4, second.log.count { it.startsWith("go") })
        second.reviews.deleteGame(game.id)
        assertNull(second.reviews.getReview(id)); assertTrue(second.reviews.games.value.isEmpty())
    }

    @Test fun aCancelledReviewIsStoredAsCancelledAndStartsOver() = test {
        val p = Process("evidence-hang")
        val game = p.reviews.importPgn("1. e4 e5 *", null).single()
        val id = p.reviews.startReview(game.id, ReviewOptions(12, 3))
        p.reviews.review(id).first { it.status == ReviewStatus.RUNNING }
        p.reviews.cancelReview(id)
        assertEquals(ReviewStatus.CANCELLED, p.reviews.getReview(id)!!.status)
        assertNotEquals(id, p.reviews.startReview(game.id, ReviewOptions(12, 3)))
        assertThrows(IllegalArgumentException::class.java) { runBlocking { p.deck.makeCardsFromReview(id) } }
    }

    @Test fun cardsComeFromAReviewAndAreGradedAndPractised() = test {
        val p = Process("evidence")
        val game = p.reviews.importPgn("1. e4 e5 2. Nf3 Nc6 3. Bb5 a6 *", null).single()
        val id = p.reviews.startReview(game.id, ReviewOptions(12, 3), ).also { p.reviews.review(it).last() }
        assertEquals(0, p.deck.madeFrom(game.id))
        val made = p.deck.makeCardsFromReview(id)
        assertTrue(made.created > 0); assertEquals(made.created, p.deck.madeFrom(game.id))
        assertEquals("a second time only skips", 0, p.deck.makeCardsFromReview(id).created)
        val due = p.deck.dueCards()
        assertEquals(made.created, due.size); assertEquals(made.created, p.deck.stats.value.due)
        assertTrue(due.all { it.source.startsWith("? – ?, move ") })
        val round = p.socratic.start(SocraticSource.FromCard(due.first().id))
        assertEquals(due.first().fen, round.fen)
        assertNotNull(p.socratic.start(SocraticSource.FromReview(id, null)).fen)
        val best = Json.parse(p.data.reviews.get(id)!!.plies.first { it.ply == due.first().ply }.plyJson).o()["bestMove"].o()["uci"] as String
        val grade = p.deck.grade(due.first().id, best, 900, 0)
        assertTrue(grade.correct); assertTrue(grade.nextDueMillis > System.currentTimeMillis())
        assertEquals(made.created - 1, p.deck.dueCards().size)
    }

    @Test fun guessRoundsMatchTheDesktop() = test {
        val p = Process("evidence-socratic")
        val levels = app.luna.chess.core.model.Level.entries.associateBy { it.name.lowercase() }
        for (flow in parity("socratic.json")["flows"].l().map { it.o() }) {
            val id = p.socratic.start(SocraticSource.FromFen(flow["fen"] as String)).handleId
            for (step in flow["steps"].l().map { it.o() }) {
                val error = step["error"]?.o()?.get("message") as String?
                val result = step["result"]?.o()
                val call: suspend () -> Unit = when (step["op"]) {
                    "hint" -> { {
                        settings.update { it.copy(defaultLevel = levels.getValue(step["level"] as String)) }
                        val h = p.socratic.hint(id)
                        assertEquals(result!!["text"], h.text); assertEquals((result["scoreCap"] as Number).toInt(), h.scoreCap); assertEquals(result["highlight"].l().size, h.highlight.size)
                    } }
                    "guess", "guess-again" -> { {
                        val g = p.socratic.guess(id, step["move"] as String)
                        assertEquals((result!!["score"] as Number).toInt(), g.score); assertEquals((result["rank"] as Number?)?.toInt(), g.rank)
                        assertEquals(result["classification"], Codes.classification(g.classification)); assertEquals(result["accepted"], g.accepted)
                        assertEquals(result["bestMove"].o()["san"], g.bestMove.san); assertEquals(result["lines"].l().size, g.lines.size)
                    } }
                    "hint-after-guess" -> { { p.socratic.hint(id) } }
                    else -> continue // the reveal text belonged to the old narrator
                }
                if (error == null) call() else assertEquals(error, runCatching { call() }.exceptionOrNull()?.message)
            }
        }
    }

    @Test fun lunaAnswersFromTheEnginesBrief() = test {
        val p = Process("evidence-socratic")
        val status = MutableStateFlow(LunaStatus())
        val asked = ArrayList<String>()
        val runtime = ScriptedRuntime(asked, "Develop and castle.")
        val luna = LocalLunaCoach(p.searches, runtime, status, {}, io)
        val fen = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1"
        val events = luna.talk(LunaRequest(fen)).toList()
        assertTrue(events.first() is LunaEvent.Status)
        assertTrue(events.any { it is LunaEvent.Brief && it.bestMove == "a3" })
        assertTrue((events.last() as LunaEvent.Done).text.isNotBlank())
        val searches = p.log.count { it.startsWith("go") }
        luna.talk(LunaRequest(fen)).toList()
        assertEquals("the brief is kept", searches, p.log.count { it.startsWith("go") })
        val over = runCatching { luna.talk(LunaRequest("7k/6Q1/6K1/8/8/8/8/8 b - - 0 1")).toList() }.exceptionOrNull()
        assertEquals("The game is over in that position, so there is nothing left to explain", over?.message)
        status.value = LunaStatus(LunaState.UNAVAILABLE, "Download Luna's model first")
        assertEquals("Download Luna's model first", runCatching { luna.talk(LunaRequest(fen)).toList() }.exceptionOrNull()?.message)
        val packet = luna.evidence(fen)
        assertEquals("opening", packet.phase); assertTrue(packet.raw.startsWith("{"))
    }

    @Test fun theConversationStartsWithLuna() {
        fun said(player: Boolean, text: String) = LunaMessage(player, text)
        assertTrue(LocalLunaCoach.history(listOf(said(true, "What's going on?"))).isEmpty())
        assertEquals(1, LocalLunaCoach.history(listOf(said(true, "What about Nf6?"))).size)
        assertEquals(2, LocalLunaCoach.history(listOf(said(true, "x"), said(false, "a"), said(true, "b"))).size)
    }
}

private class ScriptedRuntime(val asked: MutableList<String>, val answer: String) : LunaRuntime {
    override val ready = false
    override val modelName = "script"
    override suspend fun ensureReady() = Unit
    override suspend fun chat(
        messages: List<app.luna.chess.coach.luna.ChatMessage>, options: app.luna.chess.coach.luna.GenerationOptions, onToken: suspend (String) -> Unit,
    ): app.luna.chess.coach.luna.ChatReply {
        asked += messages.last().content
        onToken(answer)
        return app.luna.chess.coach.luna.ChatReply(answer)
    }
}
