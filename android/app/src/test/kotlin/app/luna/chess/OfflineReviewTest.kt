package app.luna.chess

import android.app.Application
import androidx.lifecycle.SavedStateHandle
import app.luna.chess.coach.pgn.Pgn
import app.luna.chess.core.AnalysisUpdate
import app.luna.chess.core.EngineAnalysis
import app.luna.chess.core.EngineState
import app.luna.chess.core.EngineStatus
import app.luna.chess.core.Luna
import app.luna.chess.core.LunaEvent
import app.luna.chess.core.LunaRequest
import app.luna.chess.core.LunaState
import app.luna.chess.core.LunaStatus
import app.luna.chess.core.ReviewOptions
import app.luna.chess.core.ReviewStatus
import app.luna.chess.core.fake.FakeSettingsStore
import app.luna.chess.data.LunaData
import app.luna.chess.di.AppContainer
import app.luna.chess.di.openReview
import app.luna.chess.di.quickReview
import app.luna.chess.services.LocalReviews
import app.luna.chess.services.OnlineGames
import app.luna.chess.services.Searches
import app.luna.chess.services.cloud.CloudGate
import app.luna.chess.services.cloud.EitherLuna
import app.luna.chess.services.cloud.GatedEngineAnalysis
import app.luna.chess.services.cloud.GatedSearches
import app.luna.chess.ui.games.reviewLabel
import app.luna.chess.ui.review.ReviewSections
import app.luna.chess.ui.review.ReviewViewModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.IOException

private const val PGN = "1. e4 e5 2. Nf3 Nc6 3. Bb5 a6 *"

/** Reviews over real SQLite while the internet comes and goes. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class OfflineReviewTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val online = MutableStateFlow(true)
    private val gate = CloudGate(online, scope, retryMillis = 100)
    private val cloud = ScriptedSearches()
    private val phone = ScriptedSearches()
    private val searches = GatedSearches(cloud, phone, gate)
    private lateinit var data: LunaData
    private lateinit var reviews: LocalReviews
    private val fens = Pgn.parsePgnText(PGN).single().let { g -> listOf(g.plies.first().fenBefore) + g.plies.map { it.fenAfter } }

    @Before fun open() {
        RuntimeEnvironment.getApplication().deleteDatabase("offline.db")
        data = LunaData(RuntimeEnvironment.getApplication(), "offline.db")
        reviews = LocalReviews({ data.games }, { data.reviews }, searches, OnlineGames(Dispatchers.IO) { _, _ -> error("no network in tests") }, FakeSettingsStore(), scope, Dispatchers.IO)
    }
    @After fun close() { scope.cancel(); data.close() }
    private fun test(body: suspend () -> Unit) = runBlocking { withTimeout(20_000) { body() } }

    @Test fun aGameMovesToThePhoneAndBackWithoutLosingAPosition() = test {
        // The internet goes away while the cloud is on its third position, and says nothing more.
        cloud.gate = { if (it == 2) { online.value = false; awaitCancellation() } }
        phone.gate = { if (it == 2) { cloud.gate = {}; online.value = true } }
        val out = searches.game(fens, 16, 3).toList()
        assertEquals(fens, out.map { it.fen })
        assertEquals("each position once", fens.size, cloud.searched.size + phone.searched.size)
        assertEquals(3, phone.searched.size)
    }

    @Test fun aBrokenCloudIsLeftAloneForAWhileAndThenUsedAgain() = test {
        val broken = object : Searches by cloud {
            var asked = 0
            override fun game(fens: List<String>, depth: Int, multipv: Int, turn: suspend () -> Unit) = flow { asked++; if (asked == 1) throw IOException("lost"); fens.forEach { emit(cloud.review(it, depth, multipv)) } }
        }
        phone.gate = { if (it == 1) while (!gate.isOpen) delay(5) }
        assertEquals(fens, GatedSearches(broken, phone, gate).game(fens, 16, 3).toList().map { it.fen })
        assertEquals("asked again after the pause, not at every move", 2, broken.asked); assertEquals(2, phone.searched.size)
    }

    @Test fun withoutInternetTheQuickReviewGoesFirst() = test {
        online.value = false
        val game = reviews.importPgn(PGN, null).single()
        val started = CompletableDeferred<Unit>(); val go = CompletableDeferred<Unit>()
        phone.gate = { if (it == 1) { started.complete(Unit); go.await() } }
        val full = reviews.startReview(game.id, ReviewOptions(16, 3)); started.await()
        val quick = reviews.startReview(game.id, quickReview())
        assertNotEquals("the full one is not finished, so it cannot stand in", full, quick)
        assertTrue(reviews.reviewsOf(game.id).all { it.active })
        go.complete(Unit)
        assertEquals(ReviewStatus.DONE, reviews.review(quick).last().status)
        assertTrue("at most the search that was already running came before it", reviews.getReview(full)!!.done <= 1)
        val done = reviews.review(full).last()
        assertEquals(ReviewStatus.DONE, done.status); assertEquals(6, done.plies.size); assertEquals(16 to 3, done.depth to done.multiPv)
        assertTrue(cloud.searched.isEmpty())
        assertEquals("the finished full review serves both", full, reviews.startReview(game.id, quickReview()))
        reviews.games.first { it.single().reviewId == full } // the games list opens the better one, although the quick one was started later
    }

    @Test fun aQuickReviewDoesNotWaitForTheCloud() = test {
        val game = reviews.importPgn(PGN, null).single()
        val started = CompletableDeferred<Unit>(); val awake = CompletableDeferred<Unit>()
        cloud.gate = { started.complete(Unit); awake.await() } // still waking up
        val full = reviews.startReview(game.id, ReviewOptions(16, 3)); started.await()
        val quick = reviews.startReview(game.id, quickReview().copy(onPhone = true))
        val read = reviews.review(quick).last()
        assertEquals(ReviewStatus.DONE, read.status); assertEquals(6, read.plies.size); assertEquals(fens.size, phone.searched.count { it.startsWith("10/1 ") })
        assertTrue("the full one is still being made", reviews.getReview(full)!!.let { it.running && it.done == 0 })
        awake.complete(Unit)
        assertEquals(ReviewStatus.DONE, reviews.review(full).last().status); assertEquals("and by the cloud alone", fens.size, cloud.searched.count { it.startsWith("16/3 ") }); assertEquals(fens.size, phone.searched.size)
    }

    @Test fun aPhoneThatCannotSearchLeavesTheQuickReviewToTheCloud() = test {
        phone.gate = { if (it == 3) throw IllegalStateException("Stockfish stopped") }
        val game = reviews.importPgn(PGN, null).single()
        val read = reviews.review(reviews.startReview(game.id, quickReview().copy(onPhone = true))).last()
        assertEquals(ReviewStatus.DONE, read.status); assertEquals(6, read.plies.size)
        assertEquals(3, phone.searched.size); assertEquals("only what was missing", fens.size - 3, cloud.searched.size)
    }

    @Test fun aFullReviewStartedOfflineMovesToTheCloud() = test {
        online.value = false
        phone.gate = { if (it == 3) online.value = true }
        val game = reviews.importPgn(PGN, null).single()
        assertEquals(ReviewStatus.DONE, reviews.review(reviews.startReview(game.id, ReviewOptions(16, 3))).last().status)
        assertEquals(4, phone.searched.size); assertEquals(3, cloud.searched.size)
    }

    /** The daily sync reviews new games by itself, less deep than Settings ask for. */
    @Test fun aGameOpensWithWhatItsReviewAlreadyHas() = test {
        val app = object : AppContainer by app.luna.chess.di.FakeAppContainer() { override val reviews = this@OfflineReviewTest.reviews }
        val game = reviews.importPgn(PGN, null).single()
        val started = CompletableDeferred<Unit>(); val go = CompletableDeferred<Unit>()
        cloud.gate = { if (it == 3) { started.complete(Unit); go.await() } }
        val daily = reviews.startReview(game.id, ReviewOptions(12, 1)); started.await()
        reviews.games.first { it.single().reviewId == daily }
        // The third search can begin before the moves of the first two are stored.
        while (reviews.getReview(daily)!!.plies.isEmpty()) delay(5)
        assertEquals("not called reviewed yet", "review not finished", reviewLabel(reviews.games.value.single().reviewStatus))

        assertEquals("goes on from the moves it has", daily, app.openReview(game.id))
        assertTrue(reviews.getReview(daily)!!.let { it.running && it.plies.isNotEmpty() })
        assertEquals("the full one runs behind it", setOf(12 to 1, 16 to 3), reviews.reviewsOf(game.id).map { it.depth to it.multiPv }.toSet())
        reviews.reviewsOf(game.id).first { it.id != daily }.let { reviews.cancelReview(it.id) }
        go.complete(Unit)
        assertEquals(ReviewStatus.DONE, reviews.review(daily).last().status)
        reviews.games.first { reviewLabel(it.single().reviewStatus) == "reviewed" }
        assertEquals(daily, app.openReview(game.id)); assertEquals(ReviewStatus.DONE, reviews.getReview(daily)!!.status)
    }

    @Test fun aSideLineMoveIsGradedAsTheReviewGradesIt() = test {
        val game = reviews.importPgn(PGN, null).single()
        val id = reviews.startReview(game.id, ReviewOptions(12, 1)); val review = reviews.review(id).last()
        val searches = cloud.searched.size
        for (p in reviews.game(game.id)!!.plies) assertEquals("the game's own moves come out the same", review.plies[p.ply - 1].copy(ply = 0), reviews.gradeMove(id, p.fenBefore, p.uci))
        assertEquals("nothing is searched that the review knows", searches, cloud.searched.size)
        val third = reviews.game(game.id)!!.plies[2]
        val side = reviews.gradeMove(id, third.fenBefore, "b1c3"); assertEquals("Nc3", side.san)
        assertEquals("only the new position", searches + 1, cloud.searched.size)
        online.value = false
        val next = reviews.gradeMove(id, Pgn.parsePgnText("1. e4 e5 2. Nc3 *").single().plies.last().fenAfter, "g8f6")
        assertEquals("Nf6", next.san); assertEquals("goes on from it, on the phone now", 1, phone.searched.size)
        assertEquals(review, reviews.getReview(id)); assertTrue(runCatching { reviews.gradeMove(id, third.fenBefore, "b1b5") }.isFailure)
    }

    @Test fun aCancelledReviewIsNotCalledReviewed() = test {
        val game = reviews.importPgn(PGN, null).single()
        val started = CompletableDeferred<Unit>()
        cloud.gate = { if (it == 2) { started.complete(Unit); awaitCancellation() } }
        val id = reviews.startReview(game.id, ReviewOptions(12, 1)); started.await(); reviews.cancelReview(id)
        reviews.games.first { it.single().reviewStatus == ReviewStatus.CANCELLED }
        assertNull(reviewLabel(ReviewStatus.CANCELLED))
    }

    private class Engine(name: String, private val fail: Boolean = false) : EngineAnalysis {
        override val status = MutableStateFlow(EngineStatus(name = name, state = if (fail) EngineState.OFFLINE else EngineState.READY, error = if (fail) "lost" else null))
        override fun analyze(fen: String, depth: Int, multiPv: Int): Flow<AnalysisUpdate> = if (fail) flow { throw IOException("lost") } else flowOf(AnalysisUpdate(depth, emptyList(), 1, final = true))
        override suspend fun threat(fen: String) = if (fail) throw IOException("lost") else app.luna.chess.core.ThreatProbe(false)
        override suspend fun humanMoves(fen: String, rating: Int) = error("not used")
        override suspend fun bestMove(fen: String, strength: app.luna.chess.core.PlayStrength, history: List<String>) = null
    }

    @Test fun theAnalyzeTabFallsBackToo() = test {
        val engine = GatedEngineAnalysis(Engine("cloud", fail = true), Engine("phone"), gate, scope)
        assertEquals("an old failure is no reason to say offline", EngineState.READY, engine.status.value.state)
        assertTrue(engine.analyze(fens[0], 12, 1).last().final); assertFalse(gate.isOpen)
        assertEquals("phone", engine.status.first { it.name == "phone" }.name)
        assertFalse(engine.threat(fens[0]).real)
    }
}

/** The cloud's Luna, or the downloaded one. */
class EitherLunaTest {
    private class Voice(name: String, val fail: (Int) -> Throwable? = { null }) : Luna {
        var asked = 0
        private val words = name
        override val status = MutableStateFlow(LunaStatus(LunaState.READY, name))
        override fun talk(request: LunaRequest): Flow<LunaEvent> = flow { asked++; emit(LunaEvent.Status("…")); fail(0)?.let { throw it }; emit(LunaEvent.Token(words)); fail(1)?.let { throw it } }
        override suspend fun evidence(fen: String) = throw IOException(words)
        override suspend fun sleep() = Unit
    }
    private val online = MutableStateFlow(true)
    private val installed = MutableStateFlow(true)
    private suspend fun Luna.say() = talk(LunaRequest("fen", null, emptyList(), 1500)).toList().filterIsInstance<LunaEvent.Token>().joinToString("") { it.text }
    private fun test(cloud: Voice = Voice("cloud"), body: suspend (EitherLuna, Voice) -> Unit) = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default); val phone = Voice("phone")
        try { withTimeout(10_000) { body(EitherLuna(cloud, phone, online, installed, scope), phone) } } finally { scope.cancel() }
    }

    @Test fun onlineTheCloudAnswersAndOfflineTheDownloadedModel() = test { luna, phone ->
        assertEquals("cloud", luna.say()); assertEquals(0, phone.asked)
        online.value = false; assertEquals("phone", luna.say()); assertEquals("phone", luna.status.first { it.reason == "phone" }.reason)
        installed.value = false
        assertTrue(runCatching { luna.say() }.exceptionOrNull()!!.message!!.startsWith("Luna needs the internet, or its model")); assertEquals(1, phone.asked)
        luna.status.first { it.state == LunaState.UNAVAILABLE }
    }

    @Test fun aFailingCloudHandsOverOnlyBeforeItsFirstWord() {
        test(Voice("cloud") { if (it == 0) IOException("down") else null }) { luna, _ -> assertEquals("phone", luna.say()) }
        test(Voice("cloud") { if (it == 1) IOException("lost") else null }) { luna, phone -> assertEquals("lost", runCatching { luna.say() }.exceptionOrNull()?.message); assertEquals(0, phone.asked) }
        installed.value = false
        test(Voice("cloud") { if (it == 0) IOException("down") else null }) { luna, _ -> assertEquals("down", runCatching { luna.say() }.exceptionOrNull()?.message) }
    }
}

/** What the player sees and may choose. */
@OptIn(ExperimentalCoroutinesApi::class)
class OfflineReviewViewModelTest : VmTest() {
    private val open = MutableStateFlow(false)
    private val app by lazy { object : AppContainer by container { override val cloud = true; override val online = open; override val cloudOpen = open } }
    private fun screen(id: String) = ReviewViewModel(app, SavedStateHandle(mapOf("reviewId" to id)))

    @Test fun quickFirstThenFullInTheBackground() = test {
        val id = app.openReview("sample-learner"); val handle = SavedStateHandle(mapOf("reviewId" to id))
        val vm = ReviewViewModel(app, handle); advanceUntilIdle()
        assertEquals(10 to 1, vm.state.value.review!!.let { it.depth to it.multiPv }); assertTrue(vm.state.value.canRunFull); assertNull(vm.state.value.full)
        vm.select(4); vm.runFull(); advanceUntilIdle()
        assertTrue(vm.state.value.fullReady); assertEquals("still reading the quick one", id, vm.state.value.reviewId); assertFalse(vm.state.value.canRunFull)
        vm.showFull(); advanceUntilIdle()
        val s = vm.state.value
        assertNotEquals(id, s.reviewId); assertTrue(s.isFull); assertNull(s.full); assertEquals("the board stays", 4, s.selectedPly)
        assertEquals("also after Android rebuilds the screen", s.reviewId, handle.get<String>("reviewId"))
        assertEquals("from now on the game opens with it", s.reviewId, app.openReview("sample-learner"))
    }

    @Test fun theFullOneCanStartWhileTheQuickOneRuns() = test {
        val vm = screen(app.openReview("sample-learner")); vm.state.first { it.review?.running == true && it.game != null }
        assertTrue(vm.state.value.canRunFull); vm.runFull(); vm.state.first { it.full != null }
        advanceUntilIdle(); assertEquals(ReviewStatus.DONE, vm.state.value.review!!.status); assertTrue(vm.state.value.fullReady)
    }

    @Test fun aQuickReviewCanBeReadWhileTheFullOneIsMade() = test {
        for (online in listOf(true, false)) {
            open.value = true
            val game = if (online) "sample-learner" else "sample-opera"
            val full = app.openReview(game); val vm = screen(full); vm.state.first { it.review?.running == true && it.game != null }
            open.value = online; vm.state.first { it.canReadQuick && it.onPhone == !online }
            vm.select(2); vm.readQuick(); vm.state.first { it.reviewId != full && it.full?.running == true }
            assertFalse("once is enough", vm.state.value.canReadQuick); assertFalse("it runs already", vm.state.value.canRunFull)
            advanceUntilIdle()
            assertEquals(1, vm.state.value.review!!.multiPv); assertEquals(full, vm.state.value.full!!.id); assertTrue(vm.state.value.fullReady)
            vm.showFull(); advanceUntilIdle(); assertEquals(full, vm.state.value.reviewId); assertEquals("the board stays", 2, vm.state.value.selectedPly)
            assertFalse("nothing to wait for", vm.state.value.canReadQuick)
        }
    }

    @Test fun aQuickReviewIsNotOfferedInsideAQuickOne() = test {
        val vm = screen(app.openReview("sample-learner")); vm.state.first { it.review?.running == true && it.game != null }
        assertFalse(vm.state.value.canReadQuick)
    }

    @Test fun aCriticalMomentGlowsWhileTheReviewRunsUntilItIsLookedAt() = test {
        open.value = true
        val id = app.openReview("sample-learner"); val vm = screen(id)
        vm.state.first { it.newMoments }
        assertTrue(vm.state.value.review!!.let { it.running && it.criticalMoments.isNotEmpty() })
        vm.toggleSection(ReviewSections.SUMMARY); assertTrue("closing another section changes nothing", vm.state.value.newMoments)
        vm.toggleSection(ReviewSections.MOMENTS); assertFalse(vm.state.value.newMoments)
        advanceUntilIdle(); assertFalse("they are on the screen as they come", vm.state.value.newMoments)
        val again = screen(id); advanceUntilIdle()
        assertTrue(again.state.value.review!!.criticalMoments.isNotEmpty()); assertFalse("a finished review has no news", again.state.value.newMoments)
    }

    @Test fun backOnlineTheFullOneStartsByItself() = test {
        val quick = app.openReview("sample-learner"); advanceUntilIdle()
        open.value = true
        assertEquals("the quick one can be read at once", quick, app.openReview("sample-learner"))
        val vm = screen(quick); advanceUntilIdle(); assertTrue(vm.state.value.fullReady)
    }
}
