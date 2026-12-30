package app.luna.chess

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.test.TouchInjectionScope
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import app.luna.chess.core.BoardPrefs
import app.luna.chess.core.Coordinates
import app.luna.chess.core.ThemeMode
import app.luna.chess.core.fake.FakeChessGame
import app.luna.chess.core.fake.FakeLuna
import app.luna.chess.core.model.PositionView
import app.luna.chess.core.model.Side
import app.luna.chess.core.model.Squares
import app.luna.chess.di.ChessBinding
import app.luna.chess.di.FakeAppContainer
import app.luna.chess.di.LocalAppContainer
import app.luna.chess.nav.LunaApp
import app.luna.chess.ui.board.ChessBoard
import app.luna.chess.ui.board.cellOf
import app.luna.chess.ui.theme.LunaTheme
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Real touch input on the board: dragging, tapping and swiping must never be mistaken for each other. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w411dp-h891dp-420dpi")
class BoardDragTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    private val chess = FakeChessGame()
    private var view: PositionView by mutableStateOf(chess.view(chess.startFen))
    private var orientation by mutableStateOf(Side.WHITE)
    private var interactive by mutableStateOf(true)
    private var prefs by mutableStateOf(BoardPrefs(sounds = false))
    private var badge: Int? = null
    /** False on the guess screens: they note the move and keep showing the same position. */
    private var advances = true
    private val moves = mutableListOf<String>()
    private val swipes = mutableListOf<Int>()
    private var badgeTaps = 0
    private var ticks = 0
    private val scroll = ScrollState(0)
    private var board = Offset.Zero

    private fun show(fen: String = chess.startFen) {
        view = chess.view(fen)
        val haptics = object : HapticFeedback { override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) { ticks++ } }
        ui.setContent {
            CompositionLocalProvider(LocalHapticFeedback provides haptics) {
                LunaTheme(ThemeMode.DARK) {
                    Column(Modifier.verticalScroll(scroll)) {
                        Box(Modifier.fillMaxWidth().padding(top = 80.dp)) {
                            ChessBoard(
                                view, orientation, Modifier.onGloballyPositioned { board = it.boundsInRoot().topLeft }, interactive = interactive,
                                onMove = { moves += it; if (advances) view = chess.play(view.fen, it)!! },
                                prefs = prefs, badgeSquare = badge, onBadgeTap = { badgeTaps++ }, onSwipe = { swipes += it },
                            )
                        }
                        Spacer(Modifier.height(2000.dp))
                    }
                }
            }
        }
        ui.waitForIdle()
    }

    private val node get() = ui.onNodeWithContentDescription("Chess board", substring = true)
    private fun touch(block: TouchInjectionScope.() -> Unit) { node.performTouchInput(block); ui.waitForIdle() }

    private fun TouchInjectionScope.at(square: String): Offset {
        val m = if (prefs.coordinates == Coordinates.OUTSIDE) 14.dp.toPx() else 0f
        val sq = (width - m) / 8f
        val (c, r) = cellOf(Squares.parse(square)!!, orientation)
        return Offset(m + (c + 0.5f) * sq, (r + 0.5f) * sq)
    }
    private fun TouchInjectionScope.slide(to: Offset, pointer: Int = 0, steps: Int = 6) {
        val from = currentPosition(pointer)!!
        for (i in 1..steps) moveTo(pointer, from + (to - from) * (i / steps.toFloat()))
    }
    private fun drag(from: String, to: String) = touch { down(at(from)); slide(at(to)); up() }
    private fun tap(square: String) = touch { down(at(square)); up() }

    private fun picture(): Bitmap {
        val root = ui.activity.window.decorView
        return Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888).also { root.draw(Canvas(it)) }
    }
    /** True when a white piece's body covers the middle of [square]. */
    private fun whiteOn(square: String): Boolean {
        val sq = ui.activity.window.decorView.width / 8f
        val (c, r) = cellOf(Squares.parse(square)!!, orientation)
        return picture().getPixel((board.x + (c + 0.5f) * sq).toInt(), (board.y + (r + 0.6f) * sq).toInt()) == android.graphics.Color.WHITE
    }
    private fun save(name: String) {
        val dir = File(System.getProperty("luna.screenshots") ?: return).apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { picture().compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun legalDropPlaysOnceAndNeverSwipes() {
        show(); drag("e2", "e4")
        assertEquals(listOf("e2e4"), moves)
        assertEquals("one tick on lift, one on the move", 2, ticks)
        drag("g8", "f6")
        assertEquals(listOf("e2e4", "g8f6"), moves)
        assertEquals(emptyList<Int>(), swipes)
    }

    @Test fun illegalDropKeepsThePieceSelected() {
        show(); drag("e2", "e5")
        assertEquals(emptyList<String>(), moves)
        assertTrue("back home", whiteOn("e2"))
        tap("e4")
        assertEquals(listOf("e2e4"), moves)
    }

    @Test fun droppingOnItsOwnSquareKeepsItSelected() {
        show(); touch { down(at("e2")); slide(at("e3")); slide(at("e2")); up() }
        assertEquals(emptyList<String>(), moves)
        tap("e4")
        assertEquals(listOf("e2e4"), moves)
    }

    @Test fun offBoardDropReturnsThePiece() {
        show()
        touch { down(at("h2")); slide(Offset(width + 60f, at("h3").y)); up() }
        touch { down(at("a7").copy(y = at("a2").y)); slide(Offset(-40f, at("a3").y)); up() }
        touch { down(at("e2")); slide(Offset(at("e2").x, height + 80f)); up() }
        assertEquals(emptyList<String>(), moves)
        assertEquals(emptyList<Int>(), swipes)
        tap("e3")
        assertEquals(listOf("e2e3"), moves)
    }

    @Test fun blackOrientation() {
        orientation = Side.BLACK
        show(); drag("d2", "d4"); drag("b8", "c6")
        assertEquals(listOf("d2d4", "b8c6"), moves)
    }

    @Test fun outsideCoordinates() {
        prefs = prefs.copy(coordinates = Coordinates.OUTSIDE)
        show(); drag("b1", "c3")
        touch { down(at("a7")); slide(Offset(4f, at("a6").y)); up() }
        assertEquals("the margin is not a square", listOf("b1c3"), moves)
        drag("a7", "a6")
        orientation = Side.BLACK
        drag("h2", "h4")
        assertEquals(listOf("b1c3", "a7a6", "h2h4"), moves)
    }

    @Test fun promotionAsks() {
        show("7k/4P3/8/8/8/8/8/4K3 w - - 0 1"); drag("e7", "e8")
        assertEquals(emptyList<String>(), moves)
        ui.onNodeWithText("Cancel").performClick(); ui.waitForIdle()
        assertTrue("cancelling puts the pawn back", whiteOn("e7"))
        drag("e7", "e8")
        ui.onNodeWithContentDescription("knight").performClick(); ui.waitForIdle()
        assertEquals(listOf("e7e8n"), moves)
    }

    @Test fun castlingByTheKing() {
        show("r3k2r/8/8/8/8/8/8/R3K2R w KQkq - 0 1"); drag("e1", "g1"); drag("e8", "c8")
        assertEquals(listOf("e1g1", "e8c8"), moves)
    }

    @Test fun swipesStartAnywhereButOnAMovablePiece() {
        show()
        drag("f4", "c4"); assertEquals(listOf(1), swipes)
        drag("c5", "f5"); assertEquals(listOf(1, -1), swipes)
        drag("f7", "c7"); assertEquals("the opponent's piece", listOf(1, -1, 1), swipes)
        drag("f1", "c1"); assertEquals("a piece with no moves", listOf(1, -1, 1, 1), swipes)
        drag("b1", "g1"); assertEquals("a movable piece is dragged", 4, swipes.size)
        touch { down(at("e4")); moveBy(Offset(-40f, 0f)); up() }
        assertEquals("too short", 4, swipes.size)
        assertEquals(emptyList<String>(), moves)
    }

    @Test fun nonInteractiveBoardOnlySwipes() {
        interactive = false
        show(); tap("e2"); tap("e4")
        drag("g2", "d2")
        assertEquals(listOf(1), swipes)
        drag("e2", "e4")
        assertTrue("a vertical move belongs to the page", scroll.value > 0)
        assertEquals(emptyList<String>(), moves)
        assertEquals(listOf(1), swipes)
        assertEquals(0, ticks)
    }

    @Test fun tapTapStillWorksPositionAfterPosition() {
        show(); tap("e2"); tap("e4"); tap("e7"); tap("d7"); tap("d5"); tap("e4"); tap("d5")
        assertEquals(listOf("e2e4", "d7d5", "e4d5"), moves)
        tap("d8"); tap("d8"); tap("d5")
        assertEquals("a second tap lets go", 3, moves.size)
    }

    @Test fun badgeTapAndDragShareASquare() {
        badge = Squares.parse("e2")
        show()
        touch { val c = at("e2"); down(c + Offset(width / 8f * 0.34f, -width / 8f * 0.34f)); up() }
        assertEquals(1, badgeTaps)
        tap("e4"); assertEquals("the badge tap selected nothing", emptyList<String>(), moves)
        touch { val c = at("e2"); down(c + Offset(width / 8f * 0.34f, -width / 8f * 0.34f)); slide(at("e4")); up() }
        assertEquals(listOf("e2e4"), moves)
        assertEquals(1, badgeTaps)
    }

    @Test fun cancelPutsThePieceBack() {
        show()
        touch { down(at("e2")); slide(at("e4")); cancel() }
        assertEquals(emptyList<String>(), moves)
        assertTrue(whiteOn("e2"))
        touch { down(at("f4")); slide(at("c4")); cancel() }
        assertEquals(emptyList<Int>(), swipes)
        drag("e2", "e4")
        assertEquals(listOf("e2e4"), moves)
    }

    @Test fun aNewPositionMidDragPutsThePieceBack() {
        show()
        touch { down(at("e2")); slide(at("e3")) }
        assertFalse(whiteOn("e2"))
        view = chess.play(view.fen, "d2d4")!!
        ui.waitForIdle()
        assertTrue(whiteOn("e2"))
        touch { slide(at("e4")); up() }
        assertEquals(emptyList<String>(), moves)
        assertEquals(emptyList<Int>(), swipes)
        drag("d7", "d5")
        assertEquals(listOf("d7d5"), moves)
    }

    @Test fun losingTheTurnMidDragPutsThePieceBack() {
        show()
        touch { down(at("e2")); slide(at("e3")) }
        interactive = false
        ui.waitForIdle()
        touch { slide(at("e4")); up() }
        assertEquals(emptyList<String>(), moves)
        assertTrue(whiteOn("e2"))
    }

    @Test fun aSecondFingerIsIgnored() {
        show()
        touch {
            down(0, at("e2")); slide(at("e3")); down(1, at("d2")); slide(at("a5"), pointer = 1)
            slide(at("e4")); up(0); slide(at("h5"), pointer = 1); up(1)
        }
        assertEquals(listOf("e2e4"), moves)
        assertEquals(emptyList<Int>(), swipes)
        assertEquals(0, scroll.value)
        drag("e7", "e5")
        assertEquals(listOf("e2e4", "e7e5"), moves)
    }

    @Test fun aScrollingParentCannotTakeADrag() {
        show()
        touch { down(at("e2")); slide(at("e4"), steps = 30); up() }
        assertEquals(listOf("e2e4"), moves)
        assertEquals(0, scroll.value)
        touch { down(at("e5")); slide(at("e3"), steps = 30); slide(at("e8"), steps = 30); up() }
        assertTrue("an empty square still scrolls the page", scroll.value > 0)
        assertEquals(1, moves.size)
        assertEquals(emptyList<Int>(), swipes)
    }

    @Test fun aGuessReturnsToItsSquare() {
        advances = false
        show(); drag("e2", "e4")
        assertEquals(listOf("e2e4"), moves)
        assertTrue("rests on the target first", whiteOn("e4"))
        ui.mainClock.advanceTimeBy(500); ui.waitForIdle()
        assertTrue(whiteOn("e2")); assertFalse(whiteOn("e4"))
        drag("e2", "e3")
        assertEquals(listOf("e2e4", "e2e3"), moves)
    }

    /** Where the e-pawn is on each of the first frames after [act]. */
    private fun frames(act: () -> Unit): List<Pair<Boolean, Boolean>> {
        ui.mainClock.autoAdvance = false
        act()
        return List(14) { ui.mainClock.advanceTimeByFrame(); whiteOn("e2") to whiteOn("e4") }.also { ui.mainClock.autoAdvance = true }
    }

    @Test fun aDroppedPieceDoesNotSlideAgain() {
        show()
        val seen = frames { node.performTouchInput { down(at("e2")); slide(at("e4")); up() } }
        assertEquals(List(14) { false to true }, seen)
        assertEquals(listOf("e2e4"), moves)
    }

    @Test fun aTappedPieceSlides() {
        show(); tap("e2")
        val seen = frames { node.performTouchInput { down(at("e4")); up() } }
        val gone = seen.dropWhile { it.first }
        assertFalse("still on its way: $seen", gone.first().second)
        assertTrue(seen.last().second)
    }

    @Test fun draggingDoesNotRecompose() {
        show()
        touch { down(at("e2")); slide(at("e3")) }
        val recomposer = Recomposer.runningRecomposers.value.single()
        val before = recomposer.changeCount
        repeat(20) { i -> touch { moveTo(at("e3") + Offset(i * 7f, i * -9f)) } }
        assertEquals(before, recomposer.changeCount)
        touch { up() }
    }

    @Test fun midDragPictures() {
        prefs = prefs.copy(coordinates = Coordinates.OUTSIDE)
        show()
        touch { down(at("g1")); slide(at("f3")) }
        save("drag-board")
        touch { up() }
    }

    @Test fun midDragInTheApp() {
        ui.setContent {
            CompositionLocalProvider(LocalAppContainer provides FakeAppContainer(FakeLuna(Dispatchers.Main, stepMillis = 0), chessBinding = ChessBinding.COACH)) {
                LunaTheme(ThemeMode.DARK) { LunaApp() }
            }
        }
        ui.waitUntil(10_000) { ui.onAllNodesWithText("Depth 18", substring = true).fetchSemanticsNodes().isNotEmpty() }
        touch { down(at("d2")); slide(at("d4")) }
        save("drag-analyze")
        touch { slide(at("d8")) }
        save("drag-top-rank")
        touch { slide(at("d4")); up() }
        ui.waitUntil(10_000) { ui.onAllNodesWithText("d4").fetchSemanticsNodes().isNotEmpty() }
    }
}
