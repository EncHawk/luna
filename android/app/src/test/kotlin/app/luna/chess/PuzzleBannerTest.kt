package app.luna.chess

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import app.luna.chess.core.DeckRepository
import app.luna.chess.core.MakeCardsResult
import app.luna.chess.core.ThemeMode
import app.luna.chess.core.fake.FakeLuna
import app.luna.chess.di.AppContainer
import app.luna.chess.di.ChessBinding
import app.luna.chess.di.FakeAppContainer
import app.luna.chess.di.LocalAppContainer
import app.luna.chess.nav.LunaApp
import app.luna.chess.ui.review.PuzzleBanner
import app.luna.chess.ui.review.PuzzleMaking
import app.luna.chess.ui.theme.LunaTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Making puzzles from a reviewed game: Knightly says how it goes, and leaves when they are made. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w411dp-h891dp-420dpi")
class PuzzleBannerTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    private fun shot(name: String) {
        ui.waitForIdle()
        val dir = File(System.getProperty("luna.screenshots") ?: return).apply { mkdirs() }
        val v = ui.activity.window.decorView
        val bitmap = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888).also { v.draw(Canvas(it)) }
        File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
    private fun until(text: String) = ui.waitUntil(10_000) { ui.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }
    private fun tab(label: String) { ui.onAllNodesWithText(label).onLast().performClick(); ui.waitForIdle() }

    /** The sample deck, with an answer that waits for the test. */
    private class SlowDeck(deck: DeckRepository) : DeckRepository by deck {
        var gate = CompletableDeferred<MakeCardsResult>()
        override suspend fun makeCardsFromReview(reviewId: String): MakeCardsResult = gate.await()
    }

    @Test fun theCloudTellsHowItGoes() {
        val fake = FakeAppContainer(FakeLuna(Dispatchers.Main, stepMillis = 0), chessBinding = ChessBinding.COACH)
        val slow = SlowDeck(fake.deck)
        ui.setContent { CompositionLocalProvider(LocalAppContainer provides object : AppContainer by fake { override val deck = slow }) { LunaTheme(ThemeMode.LIGHT) { LunaApp() } } }
        tab("Games"); until("Tap a game"); ui.onAllNodesWithText("sample", substring = true, ignoreCase = true).onLast().performClick()
        until("Create puzzles from this game"); ui.onNodeWithContentDescription("Knightly, the knight").assertExists(); shot("puzzles-offer")
        ui.onNodeWithText("Create puzzles").performClick()
        until("Looking for mistakes"); ui.onNodeWithText("Creating…").assertIsDisplayed(); shot("puzzles-working")
        slow.gate.completeExceptionally(IllegalStateException("the disk is full"))
        until("That did not work: the disk is full"); shot("puzzles-failed")
        // From the menu, with another section open, the answer is still in sight.
        slow.gate = CompletableDeferred(MakeCardsResult(3, 1))
        ui.onNodeWithText("Accuracy & graph").performClick(); ui.onNodeWithContentDescription("More actions").performClick()
        ui.onNodeWithText("Create puzzles").performClick()
        until("3 new puzzles in your deck"); ui.waitForIdle(); ui.onNodeWithText("3 new puzzles in your deck").assertIsDisplayed(); shot("puzzles-made")
        ui.onNodeWithContentDescription("Knightly, the knight").assertDoesNotExist(); ui.onNodeWithText("Create puzzles").assertDoesNotExist()
        ui.onNodeWithText("Open puzzles").performClick(); until("Grade answer")
    }

    @Test fun everyAnswerFits() {
        val all = listOf(PuzzleMaking.Idle, PuzzleMaking.Working, PuzzleMaking.Made(1, 0), PuzzleMaking.Made(4, 2), PuzzleMaking.Made(0, 3), PuzzleMaking.Made(0, 0), PuzzleMaking.Failed(null))
        val look = mutableStateOf(ThemeMode.LIGHT to 1f)
        ui.setContent {
            val (mode, font) = look.value
            key(mode, font) {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, font)) {
                    LunaTheme(mode) { Surface(color = MaterialTheme.colorScheme.background) { Column(Modifier.padding(12.dp), Arrangement.spacedBy(10.dp)) { for (p in all) PuzzleBanner(p, {}, {}) } } }
                }
            }
        }
        for ((mode, font) in listOf(ThemeMode.LIGHT to 1f, ThemeMode.DARK to 1f, ThemeMode.LIGHT to 1.5f)) { look.value = mode to font; shot("puzzles-all-${mode.name.lowercase()}-$font") }
    }

    @Test @Config(qualifiers = "w360dp-h740dp-420dpi") fun everyAnswerFitsASmallPhone() {
        ui.setContent { LunaTheme(ThemeMode.LIGHT) { Surface { Column(Modifier.padding(12.dp), Arrangement.spacedBy(10.dp)) { for (p in listOf(PuzzleMaking.Idle, PuzzleMaking.Made(4, 2), PuzzleMaking.Made(0, 0))) PuzzleBanner(p, {}, {}) } } } }
        ui.onNodeWithText("Create puzzles").assertIsDisplayed(); shot("puzzles-small")
    }
}
