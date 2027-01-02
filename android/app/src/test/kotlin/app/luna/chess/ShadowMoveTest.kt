package app.luna.chess

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.lifecycle.SavedStateHandle
import app.luna.chess.core.BoardPrefs
import app.luna.chess.core.BoardTheme
import app.luna.chess.core.OpeningPrep
import app.luna.chess.core.PrepObservation
import app.luna.chess.core.ThemeMode
import app.luna.chess.core.fake.FakeLuna
import app.luna.chess.core.fake.FakeOpeningPrep
import app.luna.chess.core.model.Classification
import app.luna.chess.core.model.Move
import app.luna.chess.core.model.Piece
import app.luna.chess.core.model.PieceType
import app.luna.chess.core.model.Side
import app.luna.chess.core.model.Squares
import app.luna.chess.di.AppContainer
import app.luna.chess.di.ChessBinding
import app.luna.chess.di.FakeAppContainer
import app.luna.chess.di.LocalAppContainer
import app.luna.chess.nav.LunaNavigator
import app.luna.chess.ui.board.ArrowKind
import app.luna.chess.ui.board.BoardArrow
import app.luna.chess.ui.board.ChessBoard
import app.luna.chess.ui.board.cellOf
import app.luna.chess.ui.board.shadowsOf
import app.luna.chess.ui.learn.LearnScreen
import app.luna.chess.ui.learn.LearnViewModel
import app.luna.chess.ui.openings.OpeningsScreen
import app.luna.chess.ui.openings.OpeningsViewModel
import app.luna.chess.ui.review.ReviewScreen
import app.luna.chess.ui.review.ReviewViewModel
import app.luna.chess.ui.theme.LunaTheme
import app.luna.chess.ui.train.TrainScreen
import app.luna.chess.ui.train.TrainViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.Duration
import kotlin.math.abs

/** After a mistake the board shows the piece that should have moved as a shadow on its square; screenshots go to build/screenshots. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w411dp-h891dp-420dpi")
class ShadowMoveTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()
    private val app = FakeAppContainer(FakeLuna(Dispatchers.Main, stepMillis = 0), chessBinding = ChessBinding.COACH)
    /** Off the main thread, which a test may hold while it asks. */
    private val answers = FakeLuna(stepMillis = 0).engine
    private val nav = LunaNavigator({ _, _ -> }, {})

    private fun show(container: AppContainer = app, mode: ThemeMode = ThemeMode.DARK, content: @Composable () -> Unit) {
        ui.setContent { CompositionLocalProvider(LocalAppContainer provides container) { LunaTheme(mode) { content() } } }
        ui.waitForIdle()
    }
    private fun until(what: String, done: () -> Boolean) = ui.waitUntil(what, 10_000) { shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofMillis(50)); done() }
    private fun move(uci: String, san: String = uci) = Move(uci, san, Squares.parse(uci.take(2))!!, Squares.parse(uci.substring(2, 4))!!)

    private fun picture(name: String): Bitmap {
        ui.waitForIdle()
        val root = ui.activity.window.decorView
        val b = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888).also { root.draw(Canvas(it)) }
        System.getProperty("luna.screenshots")?.let { dir -> File(dir).mkdirs(); File(dir, "shadow-$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) } }
        return b
    }

    private enum class Look { EMPTY, SHADOW, SOLID }

    /** What stands on [square], read from the foot of the piece: every piece is filled there. */
    private fun Bitmap.look(square: Int, facing: Side): Look {
        val board = ui.onNodeWithContentDescription("Chess board", substring = true).fetchSemanticsNode().boundsInWindow
        val sq = board.width / 8
        val (c, r) = cellOf(square, facing)
        fun at(x: Float, y: Float) = getPixel((board.left + (c + x) * sq).toInt(), (board.top + (r + y) * sq).toInt())
        fun near(a: Int, b: Int) = abs(Color.red(a) - Color.red(b)) + abs(Color.green(a) - Color.green(b)) + abs(Color.blue(a) - Color.blue(b)) < 12
        val foot = at(0.5f, 0.78f)
        return if (near(foot, at(0.05f, 0.35f))) Look.EMPTY else if (near(foot, Color.WHITE) || near(foot, 0xFF403C4D.toInt())) Look.SOLID else Look.SHADOW
    }
    private fun Bitmap.look(square: String, facing: Side = Side.WHITE) = look(Squares.parse(square)!!, facing)

    @Test fun whatAMovePutsOnTheBoard() {
        fun of(fen: String, uci: String) = shadowsOf(fen, move(uci)).mapKeys { Squares.name(it.key) }.mapValues { it.value.fenChar }
        assertEquals(mapOf("f3" to 'N'), of("4k3/8/8/8/8/8/8/4K1N1 w - - 0 1", "g1f3"))
        val castling = "r3k2r/8/8/8/8/8/8/R3K2R w KQkq - 0 1"
        assertEquals(mapOf("g1" to 'K', "f1" to 'R'), of(castling, "e1g1"))
        assertEquals(mapOf("c8" to 'k', "d8" to 'r'), of(castling, "e8c8"))
        assertEquals("a king's single step is no castling", mapOf("f1" to 'K'), of(castling, "e1f1"))
        assertEquals(mapOf("a8" to 'N'), of("4k3/P7/8/8/8/8/8/4K3 w - - 0 1", "a7a8n"))
        assertEquals("nothing to move", emptyMap<String, Char>(), of("4k3/8/8/8/8/8/8/4K3 w - - 0 1", "a2a3"))
    }

    @Test fun shadowsOnEmptySquaresAndOverWhatTheyTake() {
        // Black pawn on d5 to be taken, White's own knight on f3.
        val view = app.chess.view("4k3/8/8/3p4/4P3/5N2/8/R3K2R w KQ - 0 1")
        val shadows = mapOf("d5" to Piece(Side.WHITE, PieceType.PAWN), "g1" to Piece(Side.WHITE, PieceType.KING), "f3" to Piece(Side.WHITE, PieceType.QUEEN)).mapKeys { Squares.parse(it.key)!! }
        show { ChessBoard(view, Side.WHITE, shadows = shadows, arrows = listOf(move("e4d5"), move("e1g1")).map { BoardArrow(it.from, it.to, ArrowKind.BEST) }) }
        val b = picture("board")
        assertEquals(Look.SHADOW, b.look("g1")); assertEquals(Look.SHADOW, b.look("d5"))
        assertEquals("the piece that would move is still there", Look.SOLID, b.look("e4"))
        assertEquals("the player's own piece stays as it is", Look.SOLID, b.look("f3"))
        assertEquals(Look.EMPTY, b.look("b5"))
    }

    @Test fun shadowsOnEveryBoard() {
        val fen = "r2qk2r/ppp2ppp/2n2n2/3pp3/1b2P1b1/2NP1N2/PPP1BPPP/R1BQK2R b KQkq - 0 7"
        val view = app.chess.view(fen)
        var theme by mutableStateOf(BoardTheme.entries.first())
        show { ChessBoard(view, Side.WHITE, shadows = shadowsOf(fen, move("d5d4")) + shadowsOf(fen, move("g4f3")) + shadowsOf(fen, move("f6h5")), prefs = BoardPrefs(theme = theme),
            arrows = listOf(move("d5d4"), move("g4f3"), move("f6h5")).map { BoardArrow(it.from, it.to, ArrowKind.BEST) }) }
        for (t in BoardTheme.entries) {
            theme = t; val b = picture("theme-${t.name.lowercase()}")
            for (square in listOf("d4", "f3", "h5")) assertEquals("$t $square", Look.SHADOW, b.look(square))
        }
    }

    @Test fun aCriticalMomentInAReview() {
        val id = runBlocking { app.reviews.startReview("sample-learner") }
        lateinit var vm: ReviewViewModel
        show { remember { ReviewViewModel(app, SavedStateHandle(mapOf("reviewId" to id))).also { vm = it } }; ReviewScreen(vm, nav) }
        until("the review") { vm.state.value.review?.running == false && vm.state.value.game != null }
        val wrong = vm.state.value.review!!.criticalMoments.first()
        vm.select(wrong.ply)
        val to = vm.state.value.better!!.to; val facing = vm.state.value.orientation
        assertEquals(Look.SHADOW, picture("review").look(to, facing))
        vm.select(wrong.ply - 1); assertFalse("gone with the move", picture("review-before").look(to, facing) == Look.SHADOW)
    }

    @Test fun aMissedCardInTheDeck() {
        lateinit var vm: TrainViewModel
        show { remember { TrainViewModel(app).also { vm = it } }; TrainScreen(vm, nav) }
        until("a card") { vm.state.value.view != null }
        val s = vm.state.value
        val worst = runBlocking { var all = emptyList<Move>(); answers.analyze(s.view!!.fen, 1, 99).collect { u -> all = u.lines.map { it.move } }; all.last() }
        vm.choose(worst.uci); assertFalse("nothing is given away", picture("deck-open").look(worst.to, s.orientation) == Look.SHADOW)
        vm.grade(); until("the grade") { vm.state.value.result != null }; assertFalse(vm.state.value.result!!.correct)
        until("the lines") { !vm.state.value.linesLoading }
        val best = vm.state.value.result!!.bestMove
        assertEquals(Look.SHADOW, picture("deck").look(best.to, s.orientation))
        vm.walk.step(1); assertEquals("the piece itself is there now", Look.SOLID, picture("deck-walk").look(best.to, s.orientation))
    }

    @Test fun aWrongGuess() {
        lateinit var vm: LearnViewModel
        show { remember { LearnViewModel(app, SavedStateHandle(mapOf("fen" to "6k1/5ppp/8/8/8/8/5PPP/3R2K1 w - - 0 1"))).also { vm = it } }; LearnScreen(vm, nav) }
        until("the position") { vm.state.value.view != null }
        vm.choose("h2h3"); assertEquals("nothing is given away", Look.EMPTY, picture("guess-open").look("d8"))
        vm.confirm(); until("the answer") { vm.state.value.revealed }
        assertFalse(vm.state.value.result!!.accepted)
        assertEquals(Look.SHADOW, picture("guess").look("d8"))
    }

    @Test fun aMistakeInAnOpening() {
        val base = FakeOpeningPrep(sample = false)
        val prep = object : OpeningPrep by base {
            override suspend fun record(chapterId: String, path: List<String>, uci: String): PrepObservation =
                base.record(chapterId, path, uci).let { if (uci == "a7a6") it else it.copy(classification = Classification.BLUNDER, loss = 30.0, bestSan = "O-O") }
        }
        val container = object : AppContainer by app { override val openings = prep }
        lateinit var vm: OpeningsViewModel
        show(container) { remember { OpeningsViewModel(container, SavedStateHandle()).also { vm = it } }; OpeningsScreen(vm, nav) }
        vm.openStarter("Italian"); until("the chapter") { vm.state.value.chapter != null }
        vm.goToPath(listOf("e2e4", "e7e5", "g1f3", "b8c6", "f1c4", "f8c5")); vm.play("h2h3")
        until("the verdict") { vm.state.value.chapter!!.mistake != null }
        val b = picture("opening")
        assertEquals(Look.SHADOW, b.look("g1")); assertEquals("castling brings the rook", Look.SHADOW, b.look("f1"))
        vm.play("a7a6"); until("the next verdict") { ui.onAllNodesWithText("is judging", substring = true).fetchSemanticsNodes().isEmpty() }
        assertEquals(Look.EMPTY, picture("opening-next").look("g1"))
        assertTrue(vm.state.value.chapter!!.mistake == null)
    }
}
