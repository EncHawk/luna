package app.luna.chess

import android.Manifest
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import app.luna.chess.core.ModelState
import app.luna.chess.core.ThemeMode
import app.luna.chess.core.fake.FakeLuna
import app.luna.chess.core.fake.FakeModelStore
import app.luna.chess.di.AppContainer
import app.luna.chess.di.ChessBinding
import app.luna.chess.di.FakeAppContainer
import app.luna.chess.di.LocalAppContainer
import app.luna.chess.nav.LunaApp
import app.luna.chess.ui.theme.LunaTheme
import kotlinx.coroutines.Dispatchers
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

/** Walks the whole app on the sample services and saves what each screen looks like to build/screenshots. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w411dp-h891dp-420dpi")
class ScreensTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    private fun shot(name: String) {
        ui.waitForIdle()
        val dir = File(System.getProperty("luna.screenshots") ?: return).apply { mkdirs() }
        val activity = ui.activity.window.decorView
        val bitmap = Bitmap.createBitmap(activity.width, activity.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        fun draw(v: View) { v.draw(canvas) }
        draw(activity)
        ShadowDialog.getLatestDialog()?.takeIf { it.isShowing }?.window?.decorView?.let(::draw)
        File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun open(container: AppContainer, mode: ThemeMode) = ui.setContent {
        CompositionLocalProvider(LocalAppContainer provides container) { LunaTheme(mode) { LunaApp() } }
    }
    private fun until(text: String) = ui.waitUntil(10_000) { ui.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }
    private fun tab(label: String) { ui.onAllNodesWithText(label).onLast().performClick(); ui.waitForIdle() }

    @Test fun walkThroughEveryTab() {
        open(FakeAppContainer(FakeLuna(Dispatchers.Main, stepMillis = 0), chessBinding = ChessBinding.COACH), ThemeMode.DARK)
        until("Depth 18"); shot("analyze-dark")
        ui.onNodeWithContentDescription("Ask Luna").performClick()
        until("Explain this position"); shot("luna-empty")
        ui.onNodeWithText("What's the plan here?").performClick()
        until("moves verified"); shot("luna-answer")
        ui.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        ShadowDialog.getLatestDialog()?.dismiss()
        tab("Games"); until("Tap a game"); shot("games-dark")
        tab("Openings"); shot("openings-tab")
        tab("Train"); shot("daily-tab")
        tab("Deck"); until("Grade answer"); shot("train-dark")
        tab("Guess"); until("Start round"); shot("learn-dark")
        tab("Play"); until("Start game"); shot("play-dark")
        ui.onNodeWithText("Opponent").performScrollTo().performClick(); until("Level 8"); shot("play-opponents")
        ui.onNodeWithText("Maia 1100").performScrollTo().performClick(); until("rated about 1100"); shot("play-maia")
        ui.onNodeWithContentDescription("Settings").performClick(); until("Analysis depth"); shot("settings-dark")
        ui.onNodeWithText("Board display").performScrollTo(); shot("settings-board")
        ui.onNodeWithText("Help & gestures").performScrollTo().performClick(); until("Moving through a game"); shot("help")
    }

    @Test fun fiveEngineLinesFitTheScreen() {
        val fake = FakeAppContainer(FakeLuna(Dispatchers.Main, stepMillis = 0), chessBinding = ChessBinding.COACH)
        runBlocking { fake.settings.update { it.copy(multiPv = 5) } }
        open(fake, ThemeMode.DARK)
        until("Depth 18"); ui.onNodeWithText("Step through a line").performScrollTo(); shot("analyze-five-lines")
        ui.onNodeWithText("Step through a line").performClick(); until("5. ")
        ui.onNodeWithText("5. ", substring = true).performClick()
        until("Preview · 1/")
    }

    @Test fun withTheCloudNobodyIsAskedForTheModel() {
        val fake = FakeAppContainer(FakeLuna(Dispatchers.Main, stepMillis = 0), chessBinding = ChessBinding.COACH)
        open(object : AppContainer by fake { override val models = FakeModelStore(stepMillis = 0, initial = ModelState.MISSING); override val cloud = true }, ThemeMode.DARK)
        until("Depth 18")
        ui.onNodeWithContentDescription("Ask Luna").performClick()
        until("Explain this position"); ui.onNodeWithText("What's the plan here?").performClick()
        until("moves verified"); shot("cloud-luna")
        ui.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        ShadowDialog.getLatestDialog()?.dismiss()
        ui.onNodeWithContentDescription("Show status", substring = true).performClick(); until("run in the cloud"); shot("cloud-status")
        ShadowDialog.getLatestDialog()?.dismiss()
        ui.onNodeWithContentDescription("Settings").performClick(); until("Luna answers from the cloud")
        ui.onNodeWithText("For Luna offline", substring = true).performScrollTo(); shot("cloud-settings")
        assertEquals(2, ui.onAllNodesWithText("Recommended 18–22").fetchSemanticsNodes().size)
    }

    @Test fun withoutInternet() {
        val fake = FakeAppContainer(FakeLuna(Dispatchers.Main, stepMillis = 0), chessBinding = ChessBinding.COACH)
        val off = kotlinx.coroutines.flow.MutableStateFlow(false)
        open(object : AppContainer by fake { override val models = FakeModelStore(stepMillis = 0, initial = ModelState.MISSING); override val cloud = true; override val online = off; override val cloudOpen = off }, ThemeMode.DARK)
        until("Depth 18"); tab("Games"); until("Tap a game")
        ui.onAllNodesWithText("sample", substring = true, ignoreCase = true).onLast().performClick()
        until("Run the full review"); shot("offline-quick")
        ui.onNodeWithText("Run the full review").performScrollTo().performClick(); until("The full review is ready."); shot("offline-full-ready")
        ui.onNodeWithText("Show it").performScrollTo().performClick(); until("Reviewed by Stockfish"); shot("offline-full")
        ui.onNodeWithContentDescription("Ask Luna").performClick(); until("Luna needs the internet."); shot("offline-luna")
        ui.onNodeWithText("Get Luna's model").performClick(); until("talk to Luna without internet"); shot("offline-luna-model")
    }

    @Test fun gettingTheModel() {
        val fake = FakeAppContainer(FakeLuna(Dispatchers.Main, stepMillis = 0), chessBinding = ChessBinding.COACH)
        val store = FakeModelStore(stepMillis = 0, initial = ModelState.MISSING)
        open(object : AppContainer by fake { override val models = store }, ThemeMode.LIGHT)
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        until("Depth 18"); shot("analyze-light")
        ui.onNodeWithContentDescription("Ask Luna").performClick()
        until("Get Luna's model"); shot("luna-missing")
        ui.onNodeWithText("Get Luna's model").performClick()
        until("Look again"); shot("model-missing")
        ui.onAllNodesWithText("Use mobile data").onFirst().performClick(); until("may count against"); shot("model-metered")
        ui.onAllNodesWithText("Use mobile data").onLast().performClick()
        ui.waitUntil(10_000) { store.model.value.state == ModelState.READY }
        until("Check the file"); shot("model-ready")
    }
}
