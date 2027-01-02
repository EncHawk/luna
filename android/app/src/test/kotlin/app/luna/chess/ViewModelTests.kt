package app.luna.chess

import kotlinx.coroutines.CompletableDeferred
import app.luna.chess.core.PlayHelp
import app.luna.chess.core.PlayHint
import app.luna.chess.core.PlayMove
import app.luna.chess.ui.play.Ask
import androidx.lifecycle.SavedStateHandle
import app.luna.chess.core.GameSource
import app.luna.chess.core.AllEnabled
import app.luna.chess.core.EngineAnalysis
import app.luna.chess.core.Feature
import app.luna.chess.core.FeatureGate
import app.luna.chess.core.ModelState
import app.luna.chess.core.PlayStrength
import app.luna.chess.core.ReviewStatus
import app.luna.chess.core.Settings
import app.luna.chess.core.fake.FakeLuna
import app.luna.chess.core.fake.FakeLunaCoach
import app.luna.chess.core.fake.FakeModelStore
import app.luna.chess.core.model.Classification
import app.luna.chess.core.model.Side
import app.luna.chess.core.tree.GameAt
import app.luna.chess.core.tree.MoveTree
import app.luna.chess.di.AppContainer
import app.luna.chess.di.FakeAppContainer
import app.luna.chess.ui.analyze.AnalyzeSections
import app.luna.chess.ui.analyze.AnalyzeSheet
import app.luna.chess.ui.analyze.AnalyzeViewModel
import app.luna.chess.ui.common.treeStrip
import app.luna.chess.ui.games.GamesTab
import app.luna.chess.ui.games.GamesViewModel
import app.luna.chess.ui.games.ImportSource
import app.luna.chess.ui.games.ImportViewModel
import app.luna.chess.ui.learn.LearnStatus
import app.luna.chess.ui.learn.LearnViewModel
import app.luna.chess.ui.luna.ChatMessage
import app.luna.chess.ui.luna.LunaChat
import app.luna.chess.ui.luna.LunaTopics
import app.luna.chess.ui.luna.Speaker
import app.luna.chess.ui.play.PlayViewModel
import app.luna.chess.ui.review.PuzzleMaking
import app.luna.chess.ui.review.ReviewViewModel
import app.luna.chess.ui.settings.LunaModelUi
import app.luna.chess.ui.settings.LunaModelViewModel
import app.luna.chess.ui.settings.SettingsViewModel
import app.luna.chess.ui.train.TrainViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Every ViewModel runs on the fake services in virtual time (the fakes' delays cost nothing). */
@OptIn(ExperimentalCoroutinesApi::class)
abstract class VmTest {
    protected val dispatcher: TestDispatcher = StandardTestDispatcher()
    protected lateinit var container: FakeAppContainer

    @Before fun setUp() {
        Dispatchers.setMain(dispatcher)
        container = FakeAppContainer(FakeLuna(dispatcher, CoroutineScope(SupervisorJob() + dispatcher), stepMillis = 1))
    }

    @After fun tearDown() = Dispatchers.resetMain()

    protected val FakeAppContainer.lunaRequests get() = (luna as FakeLunaCoach).requests
    protected fun test(body: suspend TestScope.() -> Unit) = runTest(dispatcher) { body() }
}

@OptIn(ExperimentalCoroutinesApi::class)
class AnalyzeViewModelTest : VmTest() {
    private fun vm(fen: String? = null) = AnalyzeViewModel(container, SavedStateHandle(if (fen == null) emptyMap() else mapOf("fen" to fen)))

    @Test fun streamsEngineLinesToTheConfiguredDepth() = test {
        val vm = vm(); advanceUntilIdle()
        val a = vm.state.value.analysis
        assertEquals(Settings().depth, a.depth)
        assertEquals(Settings().multiPv, a.lines.size)
        assertFalse(a.searching)
    }

    private fun opened(fen: String, game: GameAt) = AnalyzeViewModel(container, SavedStateHandle(mapOf("fen" to fen, "pgn" to game.pgn, "at" to game.at, "bottom" to game.bottom.name)))
    private fun AnalyzeViewModel.sans() = state.value.let { s -> s.tree.path(s.current).map { s.tree.node(it).san } }

    @Test fun aLocalGameComesWithItsMoves() = test {
        val play = PlayViewModel(container)
        play.setSide(Side.BLACK); play.newGame(); advanceUntilIdle()
        play.playMove(play.state.value.view.legalMoves.first().uci); advanceUntilIdle()
        play.step(-1)
        val s = play.state.value
        assertEquals(Side.WHITE, s.view.turn)
        val vm = opened(s.view.fen, play.gameAt()); advanceUntilIdle()
        assertEquals(s.view.fen, vm.state.value.view.fen); assertEquals(s.view.lastMove?.uci, vm.state.value.view.lastMove?.uci)
        assertEquals("the board does not turn around", Side.BLACK, vm.state.value.orientation)
        assertEquals(2, vm.sans().size); assertTrue("the move after it is there too", vm.state.value.canLast)
        vm.toStart(); assertEquals(container.chess.startFen, vm.state.value.view.fen)
    }

    @Test fun aReviewComesWithItsGameAndSideLine() = test {
        val review = ReviewViewModel(container, SavedStateHandle(mapOf("reviewId" to container.reviews.startReview("sample-learner")))); advanceUntilIdle()
        review.select(5)
        val reply = review.state.value.view!!.legalMoves.first { it.uci != review.state.value.game!!.plies[5].uci }
        val main = opened(review.state.value.view!!.fen, review.gameAt()!!); advanceUntilIdle()
        assertEquals(review.state.value.game!!.plies.take(5).map { it.san }, main.sans())
        assertEquals(review.state.value.total, main.state.value.tree.mainline.size)
        review.playOnBoard(reply.uci); advanceUntilIdle()
        val side = opened(review.state.value.view!!.fen, review.gameAt()!!); advanceUntilIdle()
        assertEquals(review.state.value.view!!.fen, side.state.value.view.fen)
        assertEquals(6, side.sans().size); assertEquals(reply.san, side.sans().last())
        assertFalse(side.state.value.tree.isMainline(side.state.value.current)); assertEquals(review.state.value.total, side.state.value.tree.mainline.size)
    }

    @Test fun aGameThatCannotBeReadLeavesThePosition() = test {
        val fen = "4k3/8/8/8/8/8/4P3/4K3 w - - 0 1"
        for (game in listOf(GameAt("1. e4 Ke4", "e2e4", Side.WHITE), GameAt("1. e4 e5 *", "e2e4 c7c5", Side.WHITE))) {
            val vm = opened(fen, game); assertEquals(fen, vm.state.value.view.fen); assertTrue(vm.state.value.atRoot)
        }
    }

    @Test fun movesStepOnePlyAndTheBoardNeverFlips() = test {
        val vm = vm(); advanceUntilIdle()
        assertEquals(Side.WHITE, vm.state.value.orientation)
        vm.playMove("e2e4"); vm.playMove("e7e5"); vm.playMove("g1f3"); advanceUntilIdle()
        assertEquals(Side.WHITE, vm.state.value.orientation)
        val nf3 = vm.state.value.current
        vm.step(-1)
        assertEquals("e5", vm.state.value.tree.node(vm.state.value.current).san)
        vm.step(-1)
        assertEquals("e4", vm.state.value.tree.node(vm.state.value.current).san)
        vm.step(1); vm.step(1)
        assertEquals(nf3, vm.state.value.current)
        vm.toStart(); assertTrue(vm.state.value.atRoot)
        vm.toEnd(); assertEquals(nf3, vm.state.value.current)
        vm.flip(); assertEquals(Side.BLACK, vm.state.value.orientation)
        vm.playMove("b8c6"); advanceUntilIdle()
        assertEquals("only Flip changes orientation", Side.BLACK, vm.state.value.orientation)
    }

    @Test fun forwardAtTheEndPlaysTheBestMoveForEachSide() = test {
        val vm = vm()
        // Pressed before the engine has said anything: it waits for a real answer.
        vm.step(1); testScheduler.runCurrent()
        assertTrue(vm.state.value.atRoot); assertTrue(vm.state.value.wantsBest)
        advanceUntilIdle()
        val s1 = vm.state.value
        assertEquals("one press, one move", 1, s1.tree.path(s1.current).size)
        assertFalse(s1.wantsBest); assertEquals(Side.BLACK, s1.view.turn)
        val best = s1.analysis.lines.first().move.uci
        vm.step(1)
        assertEquals("Black's best move, at once", best, vm.state.value.tree.node(vm.state.value.current).uci)
        val end = vm.state.value.current
        vm.step(-1); vm.step(1); assertEquals("a known move is followed, not replaced", end, vm.state.value.current)
        // Going back cancels a waiting move.
        vm.loadFen("4k3/8/8/8/8/8/4P3/4K3 w - - 0 1"); vm.step(1)
        assertTrue(vm.state.value.wantsBest)
        vm.step(-1); advanceUntilIdle(); assertTrue(vm.state.value.atRoot)
        vm.step(1); advanceUntilIdle()
        val only = vm.state.value.current; assertFalse(vm.state.value.atRoot)
        vm.toggleEngine(); vm.step(1); advanceUntilIdle()
        assertEquals("nothing is played with the engine off", only, vm.state.value.current); assertFalse(vm.state.value.canNext)
        vm.loadFen("7k/6Q1/6K1/8/8/8/8/8 b - - 0 1"); vm.toggleEngine(); vm.step(1); advanceUntilIdle()
        assertTrue(vm.state.value.atRoot); assertFalse(vm.state.value.canNext)
    }

    @Test fun aMoveNeverRestartsTheEngineDisplayFromNothing() = test {
        val vm = vm()
        while ((vm.state.value.analysis.depth ?: 0) < 15) { testScheduler.advanceTimeBy(1); testScheduler.runCurrent() }
        val before = vm.state.value.analysis
        val line = before.lines.first { it.pvUci.size > 1 }
        vm.playMove(line.move.uci) // cuts the search short
        val carried = vm.state.value.analysis
        assertTrue(carried.searching); assertEquals(line.depth - 1, carried.depth)
        assertEquals(line.pvUci.drop(1), carried.lines.single().pvUci); assertEquals(line.score, carried.score)
        var lowest = carried.depth!!
        while (vm.state.value.analysis.searching) { testScheduler.advanceTimeBy(1); testScheduler.runCurrent(); lowest = minOf(lowest, vm.state.value.analysis.depth!!) }
        assertEquals("the depth shown never drops", carried.depth, lowest)
        vm.step(-1)
        assertEquals("the unfinished search is still there", before.depth, vm.state.value.analysis.depth); assertTrue(vm.state.value.analysis.searching)
        vm.step(1)
        assertFalse("a finished position is not searched again", vm.state.value.analysis.searching)
        assertEquals(Settings().multiPv, vm.state.value.analysis.lines.size)
    }

    @Test fun playingFromAnEarlierMoveCreatesAVariation() = test {
        val vm = vm(); advanceUntilIdle()
        vm.playMove("e2e4"); vm.playMove("e7e5")
        vm.step(-1)
        vm.playMove("c7c5"); advanceUntilIdle()
        val s = vm.state.value
        val e4 = s.tree.mainline.first()
        assertEquals(2, s.tree.node(e4).children.size)
        assertFalse(s.tree.isMainline(s.current))
        assertTrue(treeStrip(s.tree, s.current).any { it.hasAlternatives })
        vm.promoteVariation()
        assertTrue(vm.state.value.tree.isMainline(vm.state.value.current))
        vm.deleteFromHere(); advanceUntilIdle()
        assertEquals(e4, vm.state.value.current)
    }

    @Test fun onlyOneToolSectionIsOpenAtATime() = test {
        val vm = vm(); advanceUntilIdle()
        assertEquals(AnalyzeSections.ENGINE, vm.state.value.openSection)
        vm.toggleSection(AnalyzeSections.THREATS)
        assertEquals(AnalyzeSections.THREATS, vm.state.value.openSection)
        vm.toggleSection(AnalyzeSections.THREATS)
        assertNull(vm.state.value.openSection)
    }

    @Test fun fenAndPgnTools() = test {
        val vm = vm(); advanceUntilIdle()
        vm.loadFen("not a fen"); assertNotNull(vm.state.value.fenError)
        vm.loadFen("8/8/8/4k3/8/8/8/4K3"); advanceUntilIdle()
        assertEquals("8/8/8/4k3/8/8/8/4K3 w - - 0 1", vm.state.value.view.fen)
        assertTrue(vm.state.value.warnings.isNotEmpty())
        assertNull(vm.loadPgn("1. e4 e5 (1... c5 2. Nf3) 2. Nf3 Nc6 *"))
        assertEquals(4, vm.state.value.tree.mainline.size)
        assertTrue("(1... c5 2. Nf3)" in vm.exportPgn())
        assertNotNull(vm.loadPgn("1. e4 e5 2. Ke3"))
        assertTrue(vm.playInput("d4"))
        assertFalse(vm.playInput("Qh8"))
    }

    @Test fun threatsPreviewAndExplanation() = test {
        val vm = vm("r1bqkb1r/pppp1ppp/2n2n2/4p2Q/2B1P3/8/PPPP1PPP/RNB1K1NR b KQkq - 4 4".replace(" b ", " w ")); advanceUntilIdle()
        vm.toggleThreats(); advanceUntilIdle()
        assertNotNull(vm.state.value.threat.probe)
        val line = vm.state.value.analysis.lines.first()
        vm.enterPreview(line)
        assertNotEquals(vm.state.value.view.fen, vm.state.value.displayView.fen)
        vm.stepPreview(1); assertEquals("clamped to the PV length", minOf(2, line.pvUci.size), vm.state.value.preview!!.ply)
        vm.stepPreview(-1); assertEquals(minOf(1, line.pvUci.size - 1).coerceAtLeast(0), vm.state.value.preview!!.ply)
        vm.exitPreview(); assertNull(vm.state.value.preview)
        // A quiet move (the best move here is Qxf7#, after which nothing is left to explain).
        vm.playMove("b1c3"); advanceUntilIdle()
        vm.explainFromBadge(); advanceUntilIdle()
        assertEquals(AnalyzeSheet.LUNA, vm.state.value.sheet)
        val chat = vm.chat.state.value
        assertNull(chat.error); assertFalse(chat.busy)
        assertEquals(listOf(Speaker.PLAYER, Speaker.LUNA), chat.messages.map { it.by })
        assertEquals("White played Nc3 here. Is it a good move, and was there something better?", chat.messages[0].text)
        assertTrue(chat.messages[1].check!!.ok); assertTrue(chat.messages[1].links.isNotEmpty())
        val asked = container.lunaRequests.last()
        assertEquals("a played move is judged from before it", vm.state.value.tree.rootFen, asked.fen)
        assertTrue(chat.beforeMove)
        vm.step(-1); advanceUntilIdle()
        assertTrue("a new position is a new conversation", vm.chat.state.value.messages.isEmpty())
        vm.openSheet(AnalyzeSheet.EVIDENCE); advanceUntilIdle()
        assertNotNull(vm.state.value.evidence.packet)
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class ReviewViewModelTest : VmTest() {
    @Test fun reviewLoadsSyncsAndBranches() = test {
        val id = container.reviews.startReview("sample-learner")
        val vm = ReviewViewModel(container, SavedStateHandle(mapOf("reviewId" to id))); advanceUntilIdle()
        val s = vm.state.value
        assertEquals(ReviewStatus.DONE, s.review?.status)
        assertEquals(Side.BLACK, s.orientation)
        assertEquals(7, s.total)
        vm.select(6)
        assertTrue(vm.topic()!!.question.startsWith("Black played ${vm.state.value.game!!.plies[5].san} here, and it was marked a"))
        assertEquals(vm.state.value.game!!.plies[5].fenBefore, vm.topic()!!.at!!.fen)
        assertEquals(vm.state.value.game!!.plies[4].uci, vm.topic()!!.at!!.lastMove!!.uci)
        assertTrue(vm.state.value.selected!!.classification.isError)
        assertEquals("the right move goes on the board", vm.state.value.selected!!.bestMove, vm.state.value.better)
        assertEquals(vm.state.value.game!!.plies[5].fenBefore, vm.state.value.before)
        val line = vm.state.value.lines.first()
        vm.togglePreview(line); assertNull("one arrow at a time", vm.state.value.better); vm.togglePreview(line); assertNotNull(vm.state.value.better)
        vm.select(1); assertFalse(vm.state.value.selected!!.isCritical); assertNull("nothing was wrong", vm.state.value.better); vm.select(6)
        assertNotNull(vm.state.value.score)
        vm.step(1); assertEquals(7, vm.state.value.selectedPly)
        vm.step(1); assertEquals(7, vm.state.value.selectedPly)
        // Following the game advances; a different move opens a side line.
        vm.select(1)
        vm.playOnBoard("e7e5"); assertEquals(2, vm.state.value.selectedPly); assertNull(vm.state.value.side)
        vm.playOnBoard("b1c3")
        assertTrue(vm.state.value.side!!.inSideLine)
        assertTrue(vm.state.value.lines.isEmpty())
        vm.backToGame()
        assertNull(vm.state.value.side); assertEquals(2, vm.state.value.selectedPly)
        vm.toggleSection("graph"); vm.makePuzzles()
        assertEquals(PuzzleMaking.Working, vm.state.value.puzzles); assertEquals("the banner is in the summary", "summary", vm.state.value.openSection)
        advanceUntilIdle()
        assertEquals("the sample deck has this game's mistake already", PuzzleMaking.Made(0, 1), vm.state.value.puzzles)
        // Forward at the end of a side line plays the best move for whoever is to move; the game itself stays as it was.
        val plies = vm.state.value.game!!.plies
        vm.playOnBoard("b1c3"); assertFalse(vm.state.value.canLast); assertTrue(vm.state.value.canNext)
        vm.step(1); assertTrue(vm.state.value.searching); vm.step(1); advanceUntilIdle()
        val side = vm.state.value.side!!
        assertEquals("one search, one move", 2, side.tree.path(side.current).size); assertFalse(vm.state.value.searching)
        assertEquals(Side.WHITE, vm.state.value.view!!.turn)
        vm.step(-1); vm.step(1); assertEquals("a known move is followed", side.current, vm.state.value.side!!.current)
        vm.step(-1); vm.step(-1); vm.step(-1); vm.playOnBoard("b1a3"); vm.step(1); vm.step(-1); advanceUntilIdle()
        assertFalse("going back cancels the search", vm.state.value.side?.inSideLine == true)
        assertEquals(plies, vm.state.value.game!!.plies)
        assertTrue(vm.pgn().contains("Qxf7#"))
    }

    @Test fun sideLineMovesAreGradedLikeTheGames() = test {
        val id = container.reviews.startReview("sample-learner"); advanceUntilIdle()
        var fail = false; var asked = 0
        val app = object : app.luna.chess.di.AppContainer by container {
            override val reviews = object : app.luna.chess.core.ReviewRepository by container.reviews {
                override suspend fun gradeMove(reviewId: String, fen: String, uci: String): app.luna.chess.core.ReviewPly { asked++; if (fail) error("lost"); return container.reviews.gradeMove(reviewId, fen, uci) }
            }
        }
        val vm = ReviewViewModel(app, SavedStateHandle(mapOf("reviewId" to id))); advanceUntilIdle()
        val before = vm.state.value.review
        vm.select(4); vm.playOnBoard("e1f1")
        assertTrue(vm.state.value.grading); assertNull(vm.state.value.verdict)
        vm.playOnBoard("d7d5"); advanceUntilIdle()
        val side = vm.state.value.side!!
        assertEquals("both moves, each once", 2 to 2, side.grades.size to asked)
        val d5 = vm.state.value.verdict!!
        assertEquals("d5", d5.san); assertEquals(Side.BLACK, d5.side); assertEquals(d5.score, vm.state.value.score); assertEquals(d5.lines, vm.state.value.lines)
        assertTrue(vm.topic()!!.question.contains("d5")); assertNull("not a move of the game", vm.state.value.selected)
        vm.step(-1); assertEquals("Kf1", vm.state.value.verdict!!.san); advanceUntilIdle(); assertEquals(2, asked)
        // The game's own move, graded from a side line, comes out as in the review.
        vm.select(5); vm.playOnBoard("g7g6"); advanceUntilIdle(); val g6 = vm.state.value.verdict!!
        vm.step(-1); vm.playOnBoard("g8f6"); advanceUntilIdle()
        assertEquals(before!!.plies[5].let { it.classification to it.loss }, vm.state.value.verdict!!.let { it.classification to it.loss })
        assertTrue(vm.state.value.verdict!!.loss > g6.loss)
        assertEquals("the review is untouched", before, vm.state.value.review)
        assertEquals("a mistake beside the game shows the right move too", vm.state.value.verdict!!.bestMove, vm.state.value.better)
        assertEquals(vm.state.value.side!!.tree.fenAt(MoveTree.ROOT), vm.state.value.before)

        fail = true; vm.playOnBoard("h5f7"); advanceUntilIdle()
        assertEquals("lost", vm.state.value.gradeError); assertFalse(vm.state.value.grading)
        fail = false; vm.gradeAgain(); assertTrue(vm.state.value.grading); advanceUntilIdle()
        assertEquals("mate has a grade too", "Qxf7#", vm.state.value.verdict!!.san); assertNull(vm.state.value.gradeError)
        // Leaving the side line stops what is still being graded.
        vm.select(2); vm.playOnBoard("a2a3"); vm.backToGame(); val was = asked; advanceUntilIdle()
        assertTrue(asked <= was + 1); assertNull(vm.state.value.side)
    }

    @Test fun forwardAfterAnUnfinishedGamePlaysTheStoredBestMoveAtOnce() = test {
        val summary = container.reviews.importPgn("1. e4 e5 2. Nf3 *", null).single()
        val id = container.reviews.startReview(summary.id); advanceUntilIdle()
        val vm = ReviewViewModel(container, SavedStateHandle(mapOf("reviewId" to id))); advanceUntilIdle()
        vm.toEnd(); val best = vm.state.value.lines.first().move.uci
        vm.step(1)
        val side = vm.state.value.side!!
        assertEquals(best, side.tree.node(side.current).uci); assertFalse(vm.state.value.searching)
        vm.backToGame(); assertEquals(3, vm.state.value.selectedPly)
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class LearnViewModelTest : VmTest() {
    @Test fun idleWithoutArguments() = test {
        val vm = LearnViewModel(container, SavedStateHandle()); advanceUntilIdle()
        assertEquals(LearnStatus.IDLE, vm.state.value.status)
    }

    @Test fun hintGuessRevealAndExplain() = test {
        val vm = LearnViewModel(container, SavedStateHandle(mapOf("fen" to "6k1/5ppp/8/8/8/8/5PPP/3R2K1 w - - 0 1"))); advanceUntilIdle()
        assertEquals(LearnStatus.ASKING, vm.state.value.status)
        assertEquals(Side.WHITE, vm.state.value.orientation)
        vm.walk.step(1); assertFalse("nothing is given away before the reveal", vm.walk.state.value.away)
        vm.hint(); advanceUntilIdle()
        assertEquals(90, vm.state.value.scoreCap)
        vm.choose("d1d8"); vm.confirm()
        assertTrue(vm.state.value.confirmed)
        vm.choose("d1d2"); assertEquals("locked guess", "d1d8", vm.state.value.guess)
        advanceUntilIdle()
        assertTrue(vm.state.value.revealed)
        assertTrue(vm.state.value.result!!.accepted)
        // Now the arrows play the engine's line; mate ends it, and back returns to the position.
        vm.walk.step(1)
        assertTrue(vm.walk.state.value.away); assertEquals("d1d8", vm.walk.state.value.view!!.lastMove!!.uci); assertFalse(vm.walk.state.value.canNext)
        vm.walk.step(-1); assertFalse(vm.walk.state.value.away)
        vm.explain(); advanceUntilIdle()
        val chat = vm.chat.state.value
        assertEquals("White played Rd8# here, and it was the best move. Why does it work?", chat.messages[0].text)
        assertTrue(chat.messages[1].text.contains("Rd8#"))
        vm.newRound()
        assertTrue(vm.chat.state.value.messages.isEmpty())
        assertNull(vm.walk.state.value.from)
    }

    @Test fun startsFromAReviewMistake() = test {
        val id = container.reviews.startReview("sample-learner"); advanceUntilIdle()
        val vm = LearnViewModel(container, SavedStateHandle(mapOf("reviewId" to id))); advanceUntilIdle()
        assertEquals(LearnStatus.ASKING, vm.state.value.status)
        assertEquals("Black to move in the blunder position", Side.BLACK, vm.state.value.orientation)
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class TrainViewModelTest : VmTest() {
    @Test fun gradeShowsLinesAfterwardsAndAdvances() = test {
        val vm = TrainViewModel(container); advanceUntilIdle()
        val first = vm.state.value
        assertEquals(4, first.due.size)
        assertNotNull(first.current)
        assertTrue("no engine lines before grading", first.lines.isEmpty())
        vm.walk.step(1); advanceUntilIdle()
        assertFalse("the arrows give nothing away before grading", vm.walk.state.value.away); assertFalse(vm.walk.state.value.canNext)
        vm.choose(first.view!!.legalMoves.first().uci)
        vm.grade(); advanceUntilIdle()
        assertNotNull(vm.state.value.result)
        vm.walk.step(1)
        val walk = vm.walk.state
        assertEquals("the answer on screen is played first", vm.state.value.result!!.bestMove.uci, walk.value.tree!!.node(walk.value.current).uci)
        if (walk.value.canNext) { vm.walk.step(1); advanceUntilIdle(); assertEquals(2, walk.value.tree!!.path(walk.value.current).size); vm.walk.step(-1) }
        vm.walk.step(-1); assertFalse(walk.value.away)
        assertTrue(vm.state.value.lines.isNotEmpty())
        vm.walk.step(1); vm.next(); advanceUntilIdle()
        assertNull(vm.state.value.result); assertNull("a new card starts hidden again", walk.value.from)
        vm.toggleSection("patterns"); assertEquals("patterns", vm.state.value.openSection)
    }

    @Test fun theOfferStaysAwayOnceAGameHasItsPuzzles() = test {
        val game = container.reviews.savePlayed(null, "[White \"You\"]\n[Black \"Level 4\"]\n[Result \"0-1\"]\n\n1. f3 e5 2. g4 Qh4# 0-1", Side.WHITE)
        val id = container.reviews.startReview(game.id); advanceUntilIdle()
        fun open() = ReviewViewModel(container, SavedStateHandle(mapOf("reviewId" to id))).also { advanceUntilIdle() }
        val vm = open(); assertEquals(PuzzleMaking.Idle, vm.state.value.puzzles)
        vm.makePuzzles(); advanceUntilIdle()
        val made = vm.state.value.puzzles as PuzzleMaking.Made; assertTrue(made.created > 0)
        assertEquals("also when the review is opened again", PuzzleMaking.Made(0, made.created), open().state.value.puzzles)
    }

    @Test fun puzzlesMadeMeanwhileJoinTheOpenDeck() = test {
        val vm = TrainViewModel(container); advanceUntilIdle()
        val before = vm.state.value
        val game = container.reviews.savePlayed(null, "[White \"You\"]\n[Black \"Level 4\"]\n[Result \"0-1\"]\n\n1. f3 e5 2. g4 Qh4# 0-1", Side.WHITE)
        val id = container.reviews.startReview(game.id); advanceUntilIdle()
        val made = container.deck.makeCardsFromReview(id).created; advanceUntilIdle()
        assertTrue(made > 0)
        assertEquals(before.due.size + made, vm.state.value.due.size)
        assertEquals("the card on the board stays", before.current, vm.state.value.current)
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class PlayViewModelTest : VmTest() {
    @Test fun aRandomColourIsDrawnForEveryGame() = test {
        val draws = ArrayDeque(listOf(Side.BLACK, Side.WHITE))
        val vm = PlayViewModel(container) { draws.removeFirst() }
        vm.setSide(null); assertTrue(vm.state.value.randomSide)
        vm.newGame(); advanceUntilIdle()
        assertEquals(Side.BLACK to Side.BLACK, vm.state.value.let { it.userSide to it.orientation })
        assertEquals("the engine has White and moved", 1, vm.state.value.tree.mainline.size)
        vm.backToSetup(); assertTrue("stays chosen", vm.state.value.randomSide)
        vm.newGame(); advanceUntilIdle()
        assertEquals(Side.WHITE to Side.WHITE, vm.state.value.let { it.userSide to it.orientation }); assertTrue(vm.state.value.canMove)
        vm.backToSetup(); vm.setSide(Side.BLACK); assertFalse(vm.state.value.randomSide)
        vm.newGame(); advanceUntilIdle(); assertEquals(Side.BLACK, vm.state.value.userSide); assertTrue(draws.isEmpty())
    }

    @Test fun engineRepliesAndBoardStaysOnYourSide() = test {
        val vm = PlayViewModel(container)
        vm.setSide(Side.WHITE); vm.newGame()
        vm.playMove("e2e4"); advanceUntilIdle()
        assertEquals(2, vm.state.value.tree.mainline.size)
        assertEquals(Side.WHITE, vm.state.value.orientation)
        assertTrue(vm.state.value.canMove)
        vm.takeBack(); advanceUntilIdle()
        assertEquals(0, vm.state.value.tree.mainline.size)
    }

    @Test fun playingBlackLetsTheEngineOpen() = test {
        val vm = PlayViewModel(container)
        vm.setSide(Side.BLACK); vm.newGame(); advanceUntilIdle()
        assertEquals(Side.BLACK, vm.state.value.orientation)
        assertEquals(1, vm.state.value.tree.mainline.size)
        vm.step(-1)
        assertFalse("cannot play while browsing history", vm.state.value.canMove)
        assertEquals(MoveTree.ROOT, vm.state.value.current)
        vm.resign(); assertEquals("1-0", vm.state.value.result)
    }

    @Test fun maiaIsNamedAndGetsTheWholeGame() = test {
        val asked = ArrayList<Triple<String, PlayStrength, List<String>>>()
        val spy = object : EngineAnalysis by container.engine {
            override suspend fun bestMove(fen: String, strength: PlayStrength, history: List<String>) =
                container.engine.bestMove(fen, strength, history).also { asked += Triple(fen, strength, history) }
        }
        val vm = PlayViewModel(object : AppContainer by container { override val engine = spy })
        vm.setStrength(PlayStrength.LADDER.indexOfFirst { it.maia == 1500 })
        vm.setSide(Side.WHITE); vm.newGame()
        vm.playMove("e2e4"); advanceUntilIdle()
        val start = vm.state.value.tree.fenAt(MoveTree.ROOT)
        val (fen, strength, history) = asked.single()
        assertEquals(1500, strength.maia)
        assertEquals("earlier positions only, oldest first", listOf(start), history)
        assertTrue(" b " in fen)
        assertTrue("[Black \"Maia 1500\"]" in vm.pgn())
    }

    @Test fun everyGameIsKeptAsALocalGame() = test {
        fun local() = container.reviews.games.value.filter { it.source == GameSource.LOCAL }
        val vm = PlayViewModel(container)
        vm.setSide(Side.WHITE); vm.newGame()
        vm.resign(); advanceUntilIdle()
        assertTrue("no moves, no game", local().isEmpty())
        vm.setSide(Side.BLACK); vm.newGame(); advanceUntilIdle()
        assertTrue("only the engine has moved", vm.state.value.tree.mainline.size == 1 && local().isEmpty())
        vm.setSide(Side.WHITE)
        vm.newGame(); vm.playMove("e2e4"); advanceUntilIdle()
        assertEquals("kept while it goes on", listOf("*" to 2), local().map { it.result to it.plyCount })
        vm.playMove(vm.state.value.view.legalMoves.first().uci); advanceUntilIdle()
        vm.resign(); advanceUntilIdle()
        assertEquals("still one game", listOf("0-1" to 4), local().map { it.result to it.plyCount })
        assertEquals("You", local().single().white); assertNotNull(local().single().playedAt)

        var review: String? = null
        vm.reviewGame { review = it }; advanceUntilIdle()
        assertEquals("the review belongs to the kept game", review, local().single().reviewId)
        vm.takeBack(); advanceUntilIdle()
        assertEquals("going on after a review starts another entry", 2, local().size)
        vm.newGame(); vm.playMove("d2d4"); vm.resign(); advanceUntilIdle()
        assertTrue("the engine does not answer after you resign", vm.state.value.tree.mainline.size == 1 && !vm.state.value.thinking)
        assertEquals("kept from the first move", "0-1" to 1, local().first().let { it.result to it.plyCount }); assertEquals(3, local().size)

        val games = GamesViewModel(container); advanceUntilIdle()
        assertTrue(games.state.value.shown.isNotEmpty() && games.state.value.shown.none { it.source == GameSource.LOCAL })
        games.show(GamesTab.LOCAL)
        assertEquals(local(), games.state.value.shown)
        assertTrue(ImportViewModel(container).state.value.games.none { it.source == GameSource.LOCAL })
    }

    /** Answers when [gate] opens, so a test sees the time in between. */
    private class SlowHelp(val real: PlayHelp) : PlayHelp {
        var gate = CompletableDeferred(Unit); var luna = CompletableDeferred<String?>(null)
        val asked = ArrayList<Int>()
        override suspend fun hint(fen: String, level: Int): PlayHint { asked += level; gate.await(); return real.hint(fen, level) }
        override suspend fun bestMove(fen: String): PlayMove { gate.await(); return real.bestMove(fen) }
        override suspend fun why(fen: String) = luna.await()
    }

    private fun playing(slow: SlowHelp) = PlayViewModel(object : AppContainer by container { override val help = slow }).also { it.setSide(Side.WHITE); it.newGame() }

    @Test fun sixHintsAGameTwoForAMove() = test {
        val slow = SlowHelp(container.help); val vm = playing(slow)
        slow.gate = CompletableDeferred()
        vm.hint(); vm.hint(); advanceUntilIdle()
        assertEquals(Ask.HINT, vm.state.value.asking); assertEquals("one at a time", listOf(1), slow.asked)
        slow.gate.completeExceptionally(IllegalStateException("Stockfish took too long to start. Try again.")); advanceUntilIdle()
        assertNull(vm.state.value.asking); assertEquals("Stockfish took too long to start. Try again.", vm.state.value.error)
        assertEquals("a hint that never came is not counted", 6, vm.state.value.hintsLeft)

        slow.gate = CompletableDeferred(Unit)
        vm.hint(); advanceUntilIdle()
        assertNull("the old error goes", vm.state.value.error); assertEquals(5, vm.state.value.hintsLeft)
        vm.hint(); advanceUntilIdle(); assertEquals(listOf(1, 1, 2), slow.asked); assertEquals(4, vm.state.value.hintsLeft)
        assertFalse("nothing more to say about this move", vm.state.value.canHint)
        val told = vm.state.value.help

        vm.playMove("e2e4"); advanceUntilIdle()
        assertTrue("a move clears the hints", vm.state.value.help.hints.isEmpty())
        vm.takeBack(); advanceUntilIdle()
        assertEquals("they are still there after a take back", told, vm.state.value.help); assertEquals(4, vm.state.value.hintsLeft)

        vm.playMove("e2e4"); advanceUntilIdle()
        slow.gate = CompletableDeferred(); vm.hint(); advanceUntilIdle()
        vm.playMove(vm.state.value.view.legalMoves.first().uci); advanceUntilIdle()
        assertNull("a move ends the wait", vm.state.value.asking); assertNull(vm.state.value.error); assertEquals(4, vm.state.value.hintsLeft)
        slow.gate.complete(Unit)
        repeat(2) { vm.hint(); advanceUntilIdle(); vm.hint(); advanceUntilIdle(); vm.playMove(vm.state.value.view.legalMoves.first().uci); advanceUntilIdle() }
        assertEquals(0, vm.state.value.hintsLeft); assertFalse(vm.state.value.canHint)
        vm.newGame(); advanceUntilIdle()
        assertEquals(6 to 3, vm.state.value.hintsLeft to vm.state.value.movesLeft)
        assertTrue("a new game starts without old hints", vm.state.value.help.hints.isEmpty() && vm.state.value.canHint)
    }

    @Test fun threeMovesAGameAndLunaSaysWhy() = test {
        val slow = SlowHelp(container.help); val vm = playing(slow)
        slow.luna = CompletableDeferred()
        vm.showMove(); advanceTimeBy(1_000)
        val move = vm.state.value.help.move!!
        assertTrue("the move does not wait for Luna", vm.state.value.help.explaining); assertEquals(2, vm.state.value.movesLeft)
        assertFalse(vm.state.value.canHint); assertFalse(vm.state.value.canShowMove)
        advanceTimeBy(3_000)
        assertFalse("our own reason is shown when she is slow", vm.state.value.help.explaining); assertNull(vm.state.value.help.why); assertTrue(move.move.san in move.reason)
        slow.luna.complete("It takes the centre."); advanceUntilIdle()
        assertEquals("hers comes later", "It takes the centre.", vm.state.value.help.why)

        vm.playMove(move.move.uci); advanceUntilIdle(); vm.takeBack(); advanceUntilIdle()
        assertEquals("seen once, free from then on", move, vm.state.value.help.move); assertEquals(2, vm.state.value.movesLeft)
        repeat(2) { vm.playMove(vm.state.value.view.legalMoves.first().uci); advanceUntilIdle(); vm.showMove(); advanceUntilIdle() }
        assertEquals(0, vm.state.value.movesLeft)
        vm.playMove(vm.state.value.view.legalMoves.first().uci); advanceUntilIdle(); assertFalse(vm.state.value.canShowMove)
    }

    @Test fun strengthLadderHintAndReviewThisGame() = test {
        val vm = PlayViewModel(container)
        assertFalse("no Maia in phone v1", vm.humanMoves)
        vm.setStrength(99); advanceUntilIdle()
        assertEquals(PlayStrength.LADDER.lastIndex, vm.state.value.strengthLevel)
        assertEquals("the level is remembered", PlayStrength.LADDER.lastIndex, container.settings.settings.value.playLevel)
        vm.setSide(null); advanceUntilIdle()
        assertTrue("so is the colour", PlayViewModel(container).state.value.randomSide)
        vm.setSide(Side.WHITE); vm.newGame()
        vm.hint(); advanceUntilIdle()
        assertEquals(1, vm.state.value.help.hints.size)
        vm.playMove("e2e4"); advanceUntilIdle()
        vm.resign()
        var reviewId: String? = null
        vm.reviewGame { reviewId = it }; advanceUntilIdle()
        assertNotNull(reviewId)
        assertEquals(2, container.reviews.getReview(reviewId!!)!!.total)
        assertTrue(container.reviews.games.value.any { it.reviewId == reviewId })
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class SettingsAndGamesViewModelTest : VmTest() {
    @Test fun settingsApplyImmediatelyAndClamp() = test {
        val vm = SettingsViewModel(container)
        vm.update { it.copy(depth = 99, multiPv = 0) }; advanceUntilIdle()
        assertEquals(30, container.settings.settings.value.depth)
        assertEquals(1, container.settings.settings.value.multiPv)
        vm.resetDefaults(); advanceUntilIdle()
        assertEquals(Settings(), container.settings.settings.value)
    }

    @Test fun reviewDepthAboveSixteenIsGated() = test {
        val gated = FakeAppContainer(
            FakeLuna(dispatcher, CoroutineScope(SupervisorJob() + dispatcher), stepMillis = 1),
            object : FeatureGate { override fun isEnabled(feature: Feature) = feature != Feature.DEEP_REVIEW },
        )
        val vm = SettingsViewModel(gated)
        assertEquals(16, vm.reviewDepthRange.last)
        vm.update { it.copy(reviewDepth = 24, engineThreads = 8) }; advanceUntilIdle()
        assertEquals(16, gated.settings.settings.value.reviewDepth)
        assertEquals(4, gated.settings.settings.value.engineThreads)
        assertEquals(24, SettingsViewModel(FakeAppContainer(features = AllEnabled)).reviewDepthRange.last)
    }

    @Test fun theModelDownloadsPausesAndGoesOnWhereItStopped() = test {
        val store = FakeModelStore(stepMillis = 1_000, initial = ModelState.MISSING)
        val vm = LunaModelViewModel(object : app.luna.chess.di.AppContainer by container { override val models = store })
        vm.download()
        testScheduler.advanceTimeBy(3_500); testScheduler.runCurrent()
        assertEquals(ModelState.DOWNLOADING, vm.model.value.state)
        vm.pause(); advanceUntilIdle()
        val kept = vm.model.value.bytes
        assertEquals(ModelState.PAUSED, vm.model.value.state); assertTrue(kept > 0)
        vm.download(); testScheduler.runCurrent()
        assertTrue("nothing is downloaded twice", vm.model.value.bytes >= kept)
        advanceUntilIdle()
        assertEquals(ModelState.READY, vm.model.value.state)
        vm.confirm(LunaModelUi.Confirm.DELETE); assertEquals(LunaModelUi.Confirm.DELETE, vm.ui.value.confirm)
        vm.delete(); advanceUntilIdle()
        assertEquals(ModelState.MISSING, vm.model.value.state); assertNull(vm.ui.value.confirm)
    }

    @Test fun gamesListImportAndReview() = test {
        val games = GamesViewModel(container); advanceUntilIdle()
        assertEquals(3, games.state.value.games.size)
        val import = ImportViewModel(container)
        import.setPgn("[White \"A\"]\n[Black \"B\"]\n\n1. d4 d5 2. c4 *")
        import.import(); advanceUntilIdle()
        assertNull(import.state.value.error)
        assertEquals(4, games.state.value.games.size)
        var opened: String? = null
        import.reviewPicked { opened = it }; advanceUntilIdle()
        assertNotNull(opened)
        var reviewed: String? = null
        games.open("sample-opera") { reviewed = it }; advanceUntilIdle()
        assertEquals("r-sample-opera", reviewed)
        games.delete("sample-opera"); advanceUntilIdle()
        assertEquals(3, games.state.value.games.size)
        assertTrue(games.state.value.games.none { it.id == "sample-opera" })
    }

    @Test fun sharedPgnArrivesInTheImportDialog() = test {
        container.inbox.put("1. e4 e5 *")
        val vm = ImportViewModel(container); advanceUntilIdle()
        assertEquals("1. e4 e5 *", vm.state.value.pgn)
        assertNull("the inbox is emptied", container.inbox.pgn.value)
        container.inbox.put("1. d4 *"); advanceUntilIdle()
        assertEquals("a share while the dialog is open replaces the text", "1. d4 *", vm.state.value.pgn)
        assertEquals(ImportSource.entries, vm.sources)
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class LunaChatTest : VmTest() {
    private val start = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1"
    private fun TestScope.chat() = LunaChat(container.luna, this) { 1700 }.also { it.position(start) }

    @Test fun theConversationIsSentAndRepeatsAreNotShownTwice() = test {
        val chat = chat()
        chat.explainPosition(); advanceUntilIdle()
        assertEquals(emptyList<Any>(), container.lunaRequests.last().history)
        assertEquals(1700, container.lunaRequests.last().rating)
        chat.ask("What is threatened?"); advanceUntilIdle()
        assertEquals(listOf(false, true), container.lunaRequests.last().history.map { it.fromPlayer })
        chat.ask("And now?"); advanceUntilIdle()
        assertEquals(Speaker.NOTE, chat.state.value.messages.last().by)
        assertEquals(5, chat.state.value.messages.size)
    }

    @Test fun stoppingKeepsWhatWasSaidButNeverSendsItBack() = test {
        val slow = object : app.luna.chess.core.Luna by container.luna {
            override fun talk(request: app.luna.chess.core.LunaRequest) = kotlinx.coroutines.flow.flow {
                emit(app.luna.chess.core.LunaEvent.Token("White wants to"))
                kotlinx.coroutines.awaitCancellation()
            }
        }
        val chat = LunaChat(slow, this) { 1500 }
        chat.position(start)
        chat.ask("What's the plan here?"); advanceUntilIdle()
        assertTrue(chat.state.value.busy)
        chat.stop(); advanceUntilIdle()
        val cut = chat.state.value.messages.last()
        assertTrue(cut.cut); assertFalse(chat.state.value.busy)
        assertEquals(1, LunaChat.history(chat.state.value.messages, "Next?").size)
    }

    @Test fun anErrorCanBeTriedAgain() = test {
        val chat = LunaChat(container.luna, this) { 1500 }
        chat.position("7k/6Q1/6K1/8/8/8/8/8 b - - 0 1")
        chat.ask("Why?"); advanceUntilIdle()
        assertTrue(chat.state.value.error!!.startsWith("The game is over"))
        assertEquals(listOf(Speaker.PLAYER), chat.state.value.messages.map { it.by })
        chat.retry(); advanceUntilIdle()
        assertEquals(listOf(Speaker.PLAYER), chat.state.value.messages.map { it.by })
        assertEquals(2, container.lunaRequests.size)
    }

    @Test fun topicsNameTheSideAndTheVerdict() {
        assertEquals("Black played Qh4 here, and it was marked a blunder. Why is it wrong, and what should Black have played instead?",
            LunaTopics.move("Qh4", Side.BLACK, Classification.BLUNDER).question)
        val said = listOf(ChatMessage(Speaker.LUNA, "a"), ChatMessage(Speaker.PLAYER, "unanswered"), ChatMessage(Speaker.NOTE, "note"))
        assertEquals(listOf("a", "next"), LunaChat.history(said, "next").map { it.text })
    }
}
