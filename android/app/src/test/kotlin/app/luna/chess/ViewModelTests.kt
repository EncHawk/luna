package app.luna.chess

import androidx.lifecycle.SavedStateHandle
import app.luna.chess.core.AllEnabled
import app.luna.chess.core.Feature
import app.luna.chess.core.FeatureGate
import app.luna.chess.core.ModelVerification
import app.luna.chess.core.PlayStrength
import app.luna.chess.core.ReviewStatus
import app.luna.chess.core.Settings
import app.luna.chess.core.fake.FakeLuna
import app.luna.chess.core.model.Side
import app.luna.chess.core.tree.MoveTree
import app.luna.chess.di.FakeAppContainer
import app.luna.chess.ui.analyze.AnalyzeSections
import app.luna.chess.ui.analyze.AnalyzeSheet
import app.luna.chess.ui.analyze.AnalyzeViewModel
import app.luna.chess.ui.common.treeStrip
import app.luna.chess.ui.games.GamesViewModel
import app.luna.chess.ui.games.ImportSource
import app.luna.chess.ui.games.ImportViewModel
import app.luna.chess.ui.learn.LearnStatus
import app.luna.chess.ui.learn.LearnViewModel
import app.luna.chess.ui.play.PlayViewModel
import app.luna.chess.ui.review.ReviewViewModel
import app.luna.chess.ui.settings.ModelsViewModel
import app.luna.chess.ui.settings.SettingsViewModel
import app.luna.chess.ui.train.TrainViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.TestScope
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
        assertEquals(AnalyzeSheet.EXPLAIN, vm.state.value.sheet)
        val n = vm.narration.state.value
        assertTrue(n.text.isNotEmpty()); assertNull(n.status); assertTrue(n.claims.isNotEmpty())
        assertNotNull("evidence event reaches the UI", n.evidence)
        assertTrue(n.postCheck!!.passed)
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
        assertTrue(vm.state.value.selected!!.classification.isError)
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
        vm.makeCards(); advanceUntilIdle()
        assertNotNull(vm.state.value.cardMessage)
        assertTrue(vm.pgn().contains("Qxf7#"))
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
        vm.hint(); advanceUntilIdle()
        assertEquals(90, vm.state.value.scoreCap)
        vm.choose("d1d8"); vm.confirm()
        assertTrue(vm.state.value.confirmed)
        vm.choose("d1d2"); assertEquals("locked guess", "d1d8", vm.state.value.guess)
        advanceUntilIdle()
        assertTrue(vm.state.value.revealed)
        assertTrue(vm.state.value.result!!.accepted)
        vm.explain(); advanceUntilIdle()
        assertTrue(vm.narration.state.value.text.contains("Rd8#"))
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
        vm.choose(first.view!!.legalMoves.first().uci)
        vm.grade(); advanceUntilIdle()
        assertNotNull(vm.state.value.result)
        assertTrue(vm.state.value.lines.isNotEmpty())
        vm.next(); advanceUntilIdle()
        assertNull(vm.state.value.result)
        vm.toggleSection("patterns"); assertEquals("patterns", vm.state.value.openSection)
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class PlayViewModelTest : VmTest() {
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

    @Test fun strengthLadderHintAndReviewThisGame() = test {
        val vm = PlayViewModel(container)
        assertFalse("no Maia in phone v1", vm.humanMoves)
        vm.setStrength(99); advanceUntilIdle()
        assertEquals(PlayStrength.LADDER.lastIndex, vm.state.value.strengthLevel)
        assertEquals("the level is remembered", PlayStrength.LADDER.lastIndex, container.settings.settings.value.playLevel)
        vm.setSide(Side.WHITE); vm.newGame()
        vm.hint(); advanceUntilIdle()
        assertNotNull(vm.state.value.hint)
        vm.playMove("e2e4"); advanceUntilIdle()
        assertNull("a move clears the hint", vm.state.value.hint)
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

    @Test fun importedModelNeedsItsLicenceBeforeActivation() = test {
        val vm = ModelsViewModel(container)
        assertFalse("no downloads without the network feature", vm.downloads)
        vm.importLocal("content://com.android.providers.downloads.documents/document/7", "LFM2-1.2B-Q4_K_M.gguf"); advanceUntilIdle()
        val m = vm.library.value.installed.first { it.file == "LFM2-1.2B-Q4_K_M.gguf" }
        assertFalse(m.licenseAccepted)
        vm.activate(m.file); advanceUntilIdle()
        assertNotNull(vm.ui.value.error)
        vm.acceptLicense(m.file); advanceUntilIdle()
        vm.activate(m.file); advanceUntilIdle()
        assertNull(vm.ui.value.error)
        assertEquals(m.file, container.settings.settings.value.narratorModelFile)
        vm.verify(m.file); advanceUntilIdle()
        assertEquals(ModelVerification.VERIFIED, vm.library.value.installed.first { it.file == m.file }.verification)
    }

    @Test fun narratorModelsInstallActivateAndDelete() = test {
        val vm = ModelsViewModel(container)
        val qwen = vm.library.value.catalog.first { it.file.startsWith("Qwen") }.file
        vm.acceptCatalog(qwen, true)
        vm.installCatalog(qwen); advanceUntilIdle()
        assertTrue(vm.library.value.installed.any { it.file == qwen })
        vm.activate(qwen); advanceUntilIdle()
        assertEquals(qwen, container.settings.settings.value.narratorModelFile)
        val old = vm.library.value.installed.first { !it.active }.file
        vm.delete(old); advanceUntilIdle()
        assertFalse(vm.library.value.installed.any { it.file == old })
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
        assertEquals("paste, file and share only in phone v1", listOf(ImportSource.PGN), vm.sources)
        assertEquals(ImportSource.entries, ImportViewModel(FakeAppContainer(features = AllEnabled)).sources)
    }
}
