package app.luna.chess

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import app.luna.chess.core.EngineAnalysis
import app.luna.chess.core.GameSource
import app.luna.chess.core.PlayStrength
import app.luna.chess.core.ReviewOptions
import app.luna.chess.core.ReviewRepository
import app.luna.chess.core.ReviewStatus
import app.luna.chess.core.ThemeMode
import app.luna.chess.core.fake.FakeLuna
import app.luna.chess.core.model.Side
import app.luna.chess.di.AppContainer
import app.luna.chess.di.ChessBinding
import app.luna.chess.di.FakeAppContainer
import app.luna.chess.di.LocalAppContainer
import app.luna.chess.nav.LunaNavigator
import app.luna.chess.ui.play.Outcome
import app.luna.chess.ui.play.PlayScreen
import app.luna.chess.ui.play.PlayViewModel
import app.luna.chess.ui.theme.LunaTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.concurrent.TimeUnit

private val MATE = "f2f3 e7e5 g2g4 d8h4".split(" ")
private val STALEMATE = "e2e3 a7a5 d1h5 a8a6 h5a5 h7h5 h2h4 a6h6 a5c7 f7f6 c7d7 e8f7 d7b7 d8d3 b7b8 d3h7 b8c8 f7g6 c8e6".split(" ")
/** The start position for the third time after the last move. */
private val REPEATED = "g1f3 g8f6 f3g1 f6g8 g1f3 g8f6 f3g1 f6g8".split(" ")

/** An opponent that plays its half of [moves]. */
private class Scripted(val real: AppContainer, val moves: List<String>, override val reviews: ReviewRepository = real.reviews) : AppContainer by real {
    override val engine: EngineAnalysis = object : EngineAnalysis by real.engine {
        override suspend fun bestMove(fen: String, strength: PlayStrength, history: List<String>) =
            moves.getOrNull(history.size)?.let { uci -> chess.view(fen).legalMoves.first { it.uci == uci } } ?: real.engine.bestMove(fen, strength, history)
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class GameResultTest : VmTest() {
    private fun app(moves: List<String>, reviews: ((ReviewRepository) -> ReviewRepository)? = null): AppContainer {
        val fake = FakeAppContainer(FakeLuna(dispatcher, CoroutineScope(SupervisorJob() + dispatcher), stepMillis = 1_000), chessBinding = ChessBinding.COACH)
        return Scripted(fake, moves, reviews?.invoke(fake.reviews) ?: fake.reviews)
    }

    @Test fun everyEndHasAResult() = test {
        for ((moves, side, outcome) in listOf(Triple(MATE, Side.BLACK, Outcome.WON), Triple(MATE, Side.WHITE, Outcome.LOST), Triple(STALEMATE, Side.WHITE, Outcome.DRAWN), Triple(STALEMATE, Side.BLACK, Outcome.DRAWN), Triple(REPEATED, Side.WHITE, Outcome.DRAWN), Triple(REPEATED, Side.BLACK, Outcome.DRAWN))) {
            val app = app(moves); val vm = PlayViewModel(app); vm.setSide(side); vm.newGame(); runCurrent()
            for (i in moves.indices) if ((i % 2 == 0) == (side == Side.WHITE)) {
                while (!vm.state.value.canMove) { advanceTimeBy(500); runCurrent() }
                assertNull(vm.state.value.outcome); vm.playMove(moves[i])
            }
            while (vm.state.value.result == null) { advanceTimeBy(100); runCurrent() }
            assertEquals(outcome, vm.state.value.outcome); if (moves == REPEATED) assertEquals("Threefold repetition", vm.state.value.resultReason)
            assertFalse("the last move is seen on the board first", vm.state.value.resultOpen)
            advanceTimeBy(1_300); runCurrent()
            assertTrue(vm.state.value.resultOpen)
            assertTrue("$outcome: reviewed without being asked", vm.state.value.review!!.running)
            advanceUntilIdle()
            assertEquals(ReviewStatus.DONE, vm.state.value.review!!.status); assertEquals(moves.size, vm.state.value.review!!.done)
            // Looking at the moves does not bring it back.
            vm.closeResult(); vm.toStart(); vm.toEnd(); advanceUntilIdle(); assertFalse(vm.state.value.resultOpen)
            vm.openResult(); assertTrue(vm.state.value.resultOpen)
        }
    }

    @Test fun theReviewGoesOnDuringTheNextGame() = test {
        val app = app(emptyList()); val vm = PlayViewModel(app); vm.setSide(Side.WHITE); vm.newGame()
        vm.playMove("e2e4"); advanceUntilIdle(); vm.playMove("d2d4"); advanceUntilIdle()
        fun last() = app.reviews.games.value.first { it.source == GameSource.LOCAL && it.result == "0-1" }
        assertNull("not before the end", app.reviews.games.value.first { it.source == GameSource.LOCAL }.reviewId)
        vm.resign()
        assertTrue("nothing to see on the board first", vm.state.value.resultOpen)
        advanceTimeBy(1_500); runCurrent()
        assertEquals(ReviewStatus.RUNNING, vm.state.value.review!!.status)

        vm.backToSetup(); assertFalse(vm.state.value.resultOpen)
        vm.newGame(); vm.playMove("c2c4"); runCurrent()
        assertNull("the new game has no review yet", vm.state.value.review)
        assertTrue(app.reviews.games.value.first { it.id == last().id }.reviewStatus != ReviewStatus.DONE)
        advanceUntilIdle()
        assertEquals(ReviewStatus.DONE, last().reviewStatus); assertEquals(4, app.reviews.getReview(last().reviewId!!)!!.done)
        assertNull(vm.state.value.review); assertFalse(vm.state.value.resultOpen); assertTrue(vm.state.value.canMove)
    }

    @Test fun leavingWhileTheResultIsOnItsWayKeepsItAway() = test {
        for (leave in listOf<(PlayViewModel) -> Unit>({ it.takeBack() }, { it.newGame() }, { it.backToSetup() })) {
            val vm = PlayViewModel(app(MATE)); vm.setSide(Side.BLACK); vm.newGame(); advanceUntilIdle()
            vm.playMove("e7e5"); advanceUntilIdle(); vm.playMove("d8h4"); runCurrent()
            assertEquals(Outcome.WON, vm.state.value.outcome)
            leave(vm); advanceUntilIdle()
            assertFalse(vm.state.value.resultOpen); assertNull(vm.state.value.review)
        }
    }

    @Test fun aReviewThatCannotStartIsTriedAgain() = test {
        var broken = true
        val app = app(emptyList()) { real -> object : ReviewRepository by real {
            override suspend fun startReview(gameId: String, options: ReviewOptions): String = if (broken) throw IllegalStateException("Stockfish took too long to start") else real.startReview(gameId, options)
        } }
        val vm = PlayViewModel(app); vm.setSide(Side.WHITE); vm.newGame(); vm.playMove("e2e4"); advanceUntilIdle(); vm.resign(); advanceUntilIdle()
        assertEquals("Stockfish could not start the review (Stockfish took too long to start).", vm.state.value.error)
        assertEquals("the game is kept all the same", "0-1", app.reviews.games.value.first().result)
        broken = false
        var opened: String? = null
        vm.reviewGame { opened = it }; advanceUntilIdle()
        assertNotNull(opened); assertNull(vm.state.value.error); assertEquals(opened, vm.state.value.review!!.id)
    }

    @Test fun aGameWithoutAMoveOfYoursHasNothingToReview() = test {
        val app = app(emptyList()); val vm = PlayViewModel(app); vm.setSide(Side.BLACK); vm.newGame(); advanceUntilIdle()
        vm.resign(); advanceUntilIdle()
        assertTrue(vm.state.value.resultOpen); assertFalse(vm.state.value.youMoved); assertNull(vm.state.value.review)
        assertTrue(app.reviews.games.value.none { it.source == GameSource.LOCAL })
    }
}

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w411dp-h891dp-420dpi")
class ResultScreenTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()
    private val screen = mutableStateOf<@Composable () -> Unit>({})

    private fun shot(name: String) {
        val dir = File(System.getProperty("luna.screenshots") ?: return).apply { mkdirs() }
        val view = ui.activity.window.decorView
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bitmap))
        File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
    /** Delays of the main thread only end when Robolectric's clock is moved. */
    private fun until(what: () -> Boolean) = ui.waitUntil(10_000) { shadowOf(Looper.getMainLooper()).idleFor(20, TimeUnit.MILLISECONDS); what() }
    private fun until(text: String) = until { ui.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }

    private fun show(mode: ThemeMode, moves: List<String>, side: Side, stepMillis: Long = 0): Pair<PlayViewModel, ArrayList<String>> {
        val app = Scripted(FakeAppContainer(FakeLuna(Dispatchers.Main, stepMillis = stepMillis), chessBinding = ChessBinding.COACH), moves)
        val vm = PlayViewModel(app); val went = ArrayList<String>()
        vm.setSide(side)
        screen.value = { key(vm) { CompositionLocalProvider(LocalAppContainer provides app) { LunaTheme(mode) { Surface { PlayScreen(vm, LunaNavigator({ route, _ -> went += route }, {})) } } } } }
        ui.runOnUiThread { vm.newGame() }
        return vm to went
    }
    private fun play(vm: PlayViewModel, moves: List<String>, side: Side) {
        for (i in moves.indices) if ((i % 2 == 0) == (side == Side.WHITE)) { until { vm.state.value.canMove }; ui.runOnUiThread { vm.playMove(moves[i]) } }
    }

    private fun walk(prefix: String) {
        ui.setContent { screen.value() }
        for (mode in listOf(ThemeMode.DARK, ThemeMode.LIGHT)) for ((moves, side, title) in listOf(Triple(MATE, Side.BLACK, "You won!"), Triple(MATE, Side.WHITE, "You lost"), Triple(STALEMATE, Side.WHITE, "It’s a draw"))) {
            val (vm, went) = show(mode, moves, side); play(vm, moves, side)
            ui.mainClock.autoAdvance = false
            until { vm.state.value.resultOpen }
            ui.mainClock.advanceTimeBy(1_900)
            val name = "$prefix-${vm.state.value.outcome!!.name.lowercase()}-${mode.name.lowercase()}"
            shot("$name-moving"); ui.mainClock.autoAdvance = true
            until(title); until("Stockfish has reviewed your game"); ui.waitForIdle(); shot(name)
            ui.onNodeWithText("Review").assertIsDisplayed(); ui.onNodeWithText("New game").assertIsDisplayed()

            ui.onNodeWithText("See the board").performClick(); until("Game over")
            ui.onNodeWithText("New game").assertDoesNotExist(); ui.onNodeWithText("Review").assertDoesNotExist()
            ui.onNodeWithText("Show the result").performScrollTo().performClick(); until(title)
            ui.onNodeWithText("Review").performClick(); until { went.isNotEmpty() }
            assertEquals(listOf("review/${vm.state.value.review!!.id}"), went)
            ui.waitForIdle(); ui.onNodeWithText("New game").performClick(); until("Start game")
            ui.onNodeWithText(title).assertDoesNotExist()
        }
    }

    @Test fun wonLostAndDrawn() = walk("result")

    @Test @Config(qualifiers = "w320dp-h533dp-240dpi") fun onASmallPhone() = walk("result-small")

    @Test fun whileStockfishStillReviews() {
        ui.setContent { screen.value() }
        val (vm, _) = show(ThemeMode.DARK, emptyList(), Side.WHITE, stepMillis = 400)
        until { vm.state.value.canMove }; ui.runOnUiThread { vm.playMove("e2e4") }
        until { vm.state.value.canMove }; ui.runOnUiThread { vm.playMove("d2d4") }
        until { vm.state.value.canMove }; ui.runOnUiThread { vm.resign() }
        until("Stockfish is reviewing your game"); until("You resigned"); until { (vm.state.value.review?.done ?: 0) > 0 }; shot("result-reviewing")
        until("Stockfish has reviewed your game")
    }

    @Test fun backGoesToTheBoard() {
        ui.setContent { screen.value() }
        val (vm, _) = show(ThemeMode.LIGHT, MATE, Side.BLACK); play(vm, MATE, Side.BLACK)
        until { vm.state.value.resultOpen }; until("You won!"); ui.waitForIdle()
        ui.runOnUiThread { ui.activity.onBackPressedDispatcher.onBackPressed() }
        until("Game over"); assertFalse(vm.state.value.resultOpen); assertFalse("the app stays open", ui.activity.isFinishing)
    }

    @Test fun withoutAMoveOfYours() {
        ui.setContent { screen.value() }
        val (vm, _) = show(ThemeMode.LIGHT, emptyList(), Side.WHITE)
        ui.waitForIdle(); ui.runOnUiThread { vm.resign() }; until("nothing to review"); ui.onNodeWithText("Review").assertIsNotEnabled()
    }
}
