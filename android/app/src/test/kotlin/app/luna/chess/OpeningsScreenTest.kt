package app.luna.chess

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import app.luna.chess.core.ThemeMode
import app.luna.chess.core.fake.FakeLuna
import app.luna.chess.core.fake.FakeOpeningPrep
import app.luna.chess.di.AppContainer
import app.luna.chess.di.ChessBinding
import app.luna.chess.di.FakeAppContainer
import app.luna.chess.di.LocalAppContainer
import app.luna.chess.nav.LunaApp
import app.luna.chess.ui.theme.LunaTheme
import kotlinx.coroutines.Dispatchers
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
import java.time.Duration

/** The Openings tab inside the app, driven by touch; screenshots go to build/screenshots. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w411dp-h891dp-420dpi")
class OpeningsScreenTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()
    private lateinit var prep: FakeOpeningPrep

    private fun shot(name: String) {
        ui.waitForIdle()
        val dir = File(System.getProperty("luna.screenshots") ?: return).apply { mkdirs() }
        val activity = ui.activity.window.decorView
        val bitmap = Bitmap.createBitmap(activity.width, activity.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        fun draw(v: View) { v.draw(canvas) }
        draw(activity)
        ShadowDialog.getLatestDialog()?.takeIf { it.isShowing }?.window?.decorView?.let(::draw)
        File(dir, "openings-$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun open(mode: ThemeMode, sample: Boolean = true) {
        prep = FakeOpeningPrep(sample = sample)
        val base = FakeAppContainer(FakeLuna(Dispatchers.Main, stepMillis = 1), chessBinding = ChessBinding.COACH)
        // Everything on the main thread: Compose's test rule cannot take state changes from another one.
        val container = object : AppContainer by base { override val openings = prep }
        ui.setContent { CompositionLocalProvider(LocalAppContainer provides container) { LunaTheme(mode) { LunaApp() } } }
        ui.onAllNodesWithText("Openings").onLast().performClick()
        until("You play White")
    }

    /** Robolectric's main looper only runs a `delay` when told that time has passed. */
    private fun later() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
    private fun until(text: String) = try {
        ui.waitUntil(10_000) { later(); ui.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }
    } catch (e: ComposeTimeoutException) { shot("failed"); throw AssertionError("never saw: $text", e) }
    private fun gone(text: String) = ui.waitUntil(10_000) { later(); ui.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isEmpty() }
    private fun tap(text: String) { ui.onNode(hasText(text, substring = true) and hasClickAction()).performClick(); ui.waitForIdle() }
    private fun icon(name: String) { ui.onNodeWithContentDescription(name).performClick(); ui.waitForIdle() }
    private fun section(name: String) { ui.onNode(hasText(name) and hasClickAction()).performScrollTo().performClick(); ui.waitForIdle() }
    private fun back() { ui.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }; ui.waitForIdle() }

    @Test fun aNewPlayerIsOneTapFromAnOpening() {
        open(ThemeMode.DARK, sample = false)
        until("Tap an opening to start"); shot("home-new")
        tap("Italian"); until("In your chapter"); until("Giuoco Piano"); shot("chapter-dark")
        assertEquals(1, prep.studies.value.single().chapters.size)
        back(); until("You play White"); until("Yours ·")
        ui.onNodeWithText("Your chapters · 1").assertIsDisplayed()
    }

    @Test fun homeInBothThemes() {
        open(ThemeMode.LIGHT); until("Ruy Lopez"); shot("home-light")
        tap("You play Black"); until("Sicilian Najdorf"); shot("home-black")
        ui.onNode(hasSetTextAction()).performTextInput("ruy"); until("Marshall Attack"); shot("search")
        icon("Clear search")
        tap("Your chapters"); until("White openings"); shot("chapters")
        tap("Weak spots"); until("You played Nxe5?"); shot("weak-light")
        tap("Your chapters"); tap("Import PGN"); until("Paste PGN"); shot("import")
    }

    @Test fun aChapterFromOpeningToStockfishsLine() {
        open(ThemeMode.DARK)
        tap("Italian"); until("In your chapter")
        ui.onAllNodesWithText("O-O").onFirst().performScrollTo().performClick()
        section("Engine"); until("Depth 18"); shot("engine")
        section("Moves"); shot("moves")
        ui.onNodeWithText("Delete from here…").performScrollTo().performClick(); until("after it"); shot("delete")
        tap("Cancel")
        icon("Last move"); ui.waitForIdle(); icon("Next move")
        until("Stockfish’s own line"); shot("walk")
        tap("Back to position"); gone("Stockfish’s own line")
        icon("More actions"); tap("Switch chapter…"); until("Black openings"); shot("switch")
        tap("French"); until("Their move"); shot("chapter-black")
    }

    @Test fun exploreAndWeakSpotsInTheChapter() {
        open(ThemeMode.DARK)
        tap("Weak spots"); until("Practise it"); shot("weak-dark")
        ui.onAllNodesWithText("Practise it").onFirst().performClick(); until("In your chapter")
        section("Explore"); until("Your chapter ·"); shot("explore-dark")
        ui.onNodeWithText("4 positions").performScrollTo().performClick(); ui.onNodeWithText("Search from here").performScrollTo().performClick()
        until("4 positions added"); shot("explore-done")
        section("Weak spots"); until("Show it"); shot("chapter-weak")
    }

    @Test fun exploreInLight() {
        open(ThemeMode.LIGHT); tap("London"); until("In your chapter"); section("Explore"); until("Same position"); until("Poisoned Pawn")
        ui.onNodeWithText("Same position, other openings").performScrollTo(); shot("explore-light")
    }

    @Test @Config(qualifiers = "w360dp-h740dp-420dpi")
    fun aSmallPhoneWithLargeText() {
        RuntimeEnvironment.setFontScale(1.3f)
        open(ThemeMode.LIGHT); shot("small-home")
        tap("Weak spots"); shot("small-weak")
        tap("Your chapters"); shot("small-chapters")
        ui.onAllNodesWithText("French").onFirst().performClick(); until("In your chapter"); shot("small-chapter")
        ui.onAllNodesWithText("C00 French Defense").onLast().performTouchInput { swipeUp(startY = 0f, endY = -400f) }
        shot("small-chapter-scrolled")
        ui.onNode(hasText("Exchange", substring = true) and hasClickAction()).assertHeightIsAtLeast(48.dp).assertIsDisplayed()
        section("Explore"); until("Your chapter ·"); ui.onNodeWithText("Search from here").performScrollTo().assertIsDisplayed(); shot("small-explore")
    }

    @Test fun formsMakeChapters() {
        open(ThemeMode.DARK, sample = false)
        tap("Your chapters"); until("Nothing here yet"); shot("chapters-empty")
        tap("New chapter"); until("Study only")
        ui.onNode(hasSetTextAction()).performTextInput("My line"); shot("new-chapter")
        tap("Create"); until("Starting position"); shot("chapter-empty")
        tap("King's Pawn Game"); until("Book move"); shot("verdict-book")
        assertTrue(prep.studies.value.single().chapters.single().title == "My line")
        icon("More actions"); tap("Rename…"); until("Rename chapter"); shot("rename")
        back(); ShadowDialog.getLatestDialog()?.dismiss()
    }

}
