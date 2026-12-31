package app.luna.chess

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.unit.dp
import app.luna.chess.core.DailyPhase
import app.luna.chess.core.DailyPuzzle
import app.luna.chess.core.DailySet
import app.luna.chess.core.DailyState
import app.luna.chess.core.FollowedPlayer
import app.luna.chess.core.GameSite
import app.luna.chess.core.PuzzleReason
import app.luna.chess.core.ThemeMemory
import app.luna.chess.core.ThemeMode
import app.luna.chess.core.fake.FakeLuna
import app.luna.chess.core.model.Move
import app.luna.chess.core.model.ThemeTag
import app.luna.chess.di.AppContainer
import app.luna.chess.di.ChessBinding
import app.luna.chess.di.FakeAppContainer
import app.luna.chess.di.LocalAppContainer
import app.luna.chess.nav.LunaApp
import app.luna.chess.ui.board.cellOf
import app.luna.chess.ui.theme.LunaTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import java.io.File

/** The Daily tab on a 360 x 780 dp phone: Robolectric has no system bars, so they are taken off the height. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w360dp-h732dp-420dpi")
class DailyScreenTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()
    // On the main thread: Compose's test clock runs collectors on the thread that emits.
    private val fake = FakeAppContainer(FakeLuna(Dispatchers.Main, stepMillis = 0), chessBinding = ChessBinding.COACH)
    private val answers = FakeLuna(stepMillis = 0).engine
    private val daily = ScriptedDaily()
    private val now = System.currentTimeMillis()

    private fun shot(name: String) {
        ui.waitForIdle()
        val dir = File(System.getProperty("luna.screenshots") ?: return).apply { mkdirs() }
        val activity = ui.activity.window.decorView
        val bitmap = Bitmap.createBitmap(activity.width, activity.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        activity.draw(canvas)
        ShadowDialog.getLatestDialog()?.takeIf { it.isShowing }?.window?.decorView?.draw(canvas)
        File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** Twelve puzzles, [done] of them answered; the open ones are the fake deck's own cards, so they can be graded. */
    private fun scripted(done: Int): AppContainer {
        val cards = runBlocking { fake.deck.dueCards() }
        val old = List(done) { DailyPuzzle(cards[it % 4].copy(id = "done-$it"), PuzzleReason.DUE, solved = it % 3 != 1) }
        val open = List(12 - done) { i -> DailyPuzzle(cards.getOrNull(i)?.let { if (i == 0) it.copy(source = "Opponent-with-a-long-name – luna-learner, move 3") else it } ?: cards[0].copy(id = "open-$i"), if (i == 0) PuzzleReason.REPEATED else PuzzleReason.NEW_GAME) }
        daily.set = DailySet(old + open)
        daily.themes = listOf(
            ThemeMemory(ThemeTag.MISSED_TACTIC, 9, 14, 6, true), ThemeMemory(ThemeTag.IGNORED_THREAT, 5, 9, 5, false),
            ThemeMemory(ThemeTag.ENDGAME_TECHNIQUE, 1, 2, 2, null), ThemeMemory(ThemeTag.HUNG_PIECE, 3, 0, 0, null),
        )
        daily.state.value = DailyState(listOf(FollowedPlayer(GameSite.LICHESS, "luna-learner", now)), lastSyncMillis = now, newGames = 6, newPuzzles = 8, streakDays = 4)
        val deck = RecordingDeck(fake.deck, daily, takesMillis = 0)
        return object : AppContainer by fake { override val daily = this@DailyScreenTest.daily; override val deck = deck }
    }

    private fun open(container: AppContainer, mode: ThemeMode) {
        ui.setContent { CompositionLocalProvider(LocalAppContainer provides container) { LunaTheme(mode) { LunaApp() } } }
        ui.onAllNodesWithText("Train").onLast().performClick(); ui.waitForIdle()
    }
    private fun until(text: String) = ui.waitUntil(10_000) { ui.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }
    private fun board(): SemanticsNodeInteraction = ui.onNodeWithContentDescription("Chess board", substring = true)
    private fun ranked(): List<Move> {
        var moves = emptyList<Move>()
        runBlocking { answers.analyze(daily.set.next!!.card.fen, 1, 99).collect { u -> moves = u.lines.map { it.move } } }
        return moves
    }
    private fun play(m: Move) {
        val side = fake.chess.view(daily.set.next!!.card.fen).turn
        for (square in listOf(m.from, m.to)) {
            board().performTouchInput { val (c, r) = cellOf(square, side); click(Offset((c + .5f) * width / 8, (r + .5f) * height / 8)) }
            ui.waitForIdle()
        }
    }
    private fun closeSheet() { ShadowDialog.getLatestDialog()?.dismiss(); ui.waitForIdle() }

    @Test fun followingAPlayer() {
        open(fake, ThemeMode.LIGHT)
        until("Puzzles from your own games"); shot("daily-follow-light")
        ui.onNodeWithText("Follow").assertIsNotEnabled()
        ui.onNodeWithText("Lichess username").performTextInput("nobody")
        ui.onNodeWithText("nobody").performImeAction()
        until("No player called nobody"); shot("daily-follow-error")
        ui.onNodeWithText("Chess.com").performClick()
        ui.onNodeWithText("nobody").performTextInput("-else"); ui.onNodeWithText("Follow").performClick()
        until("Find the best move")
    }

    @Test fun answeringRight() {
        open(scripted(done = 2), ThemeMode.DARK)
        until("Find the best move"); shot("daily-playing-dark")
        val size = board().getUnclippedBoundsInRoot().run { right - left }
        assertTrue("the board keeps its size, was $size", size >= 330.dp)
        assertEquals("nothing names the theme", 0, ui.onAllNodesWithText("ignored threat", substring = true).fetchSemanticsNodes().size)
        board().performTouchInput { swipeLeft() }; ui.waitForIdle()
        ui.onNodeWithText("Find the best move", substring = true).assertIsDisplayed()
        ui.onNodeWithText("Hint").performClick(); until("Another hint"); shot("daily-hint")
        play(ranked().first()); until("is right"); shot("daily-right-dark")
        ui.onNodeWithText("Next").assertIsDisplayed()
        board().performTouchInput { swipeLeft() }; ui.waitForIdle()
        assertEquals("the board itself never steps", 0, ui.onAllNodesWithText("Back to position", substring = true).fetchSemanticsNodes().size)
        ui.onNodeWithContentDescription("Next move").performClick(); until("Back to position"); shot("daily-walk")
        ui.onNodeWithContentDescription("Ask Luna").performClick(); until("moves verified"); shot("daily-luna"); closeSheet()
        ui.onNodeWithText("Next").performClick(); until("Find the best move"); ui.onNodeWithText("3 of 12", substring = true).assertIsDisplayed()
    }

    @Test fun answeringWrongWhileGamesAreAnalysed() {
        open(scripted(done = 5), ThemeMode.LIGHT)
        daily.state.update { it.copy(phase = DailyPhase.ANALYSING, gamesDone = 1, gamesTotal = 6) }
        until("Analysing game 2 of 6"); shot("daily-playing-light")
        play(ranked().last()); until("is not it"); shot("daily-wrong-light")
        ui.onNodeWithText("Deck").performClick(); until("Grade answer")
        ui.onNodeWithText("Daily").performClick(); until("is not it") // leaving the tab loses nothing
        ui.onNodeWithContentDescription("Players and new games").performClick(); until("Follow a player"); shot("daily-players")
        ui.onNodeWithText("Allow all day in the background").performClick()
        assertEquals("android.settings.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS", shadowOf(RuntimeEnvironment.getApplication()).nextStartedActivity.action)
        ui.onNodeWithContentDescription("Stop following luna-learner").performClick(); until("Stop following luna-learner?"); shot("daily-remove")
        ui.onNodeWithText("Stop following").performClick()
        ui.waitUntil(5_000) { daily.state.value.players.isEmpty() }
    }

    @Test fun largeFontOnASmallPhone() {
        RuntimeEnvironment.setFontScale(1.5f)
        open(scripted(done = 5), ThemeMode.DARK)
        until("Find the best move"); shot("daily-large-playing")
        ui.onNodeWithText("Hint").assertIsDisplayed()
        play(ranked().last()); until("is not it"); shot("daily-large-wrong")
        ui.onNodeWithText("Next").assertIsDisplayed()
    }

    @Test fun finishedForTheDay() {
        open(scripted(done = 12), ThemeMode.DARK)
        until("Done for today"); shot("daily-done-dark")
        ui.onNodeWithContentDescription("What Luna remembers").performClick(); until("Weakest theme first."); shot("daily-memory-dark"); closeSheet()
        ui.onNodeWithText("Open the full deck").performClick(); until("Grade answer")
    }

    @Test fun finishedInLight() {
        open(scripted(done = 12), ThemeMode.LIGHT)
        until("Done for today"); shot("daily-done-light")
        ui.onNodeWithContentDescription("What Luna remembers").performClick(); shot("daily-memory-light")
    }

    @Test fun nothingToPlay() {
        val container = scripted(done = 12)
        daily.set = DailySet(emptyList())
        daily.state.update { it.copy(phase = DailyPhase.ANALYSING, gamesDone = 2, gamesTotal = 6) }
        open(container, ThemeMode.DARK)
        until("The first puzzles appear here"); shot("daily-syncing-dark")
        daily.state.update { it.copy(phase = DailyPhase.IDLE) }; until("none is due today")
        daily.state.update { it.copy(newPuzzles = 0) }; until("no mistake worth a puzzle"); shot("daily-empty")
        daily.state.update { s -> s.copy(players = s.players.map { it.copy(error = "No internet connection") }) }; until("No internet connection"); shot("daily-offline")
        ui.onNodeWithText("Get new games now").performClick(); ui.waitForIdle(); assertEquals(1, daily.syncs)
    }
}
