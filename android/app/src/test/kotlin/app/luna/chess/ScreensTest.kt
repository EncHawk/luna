package app.luna.chess

import android.Manifest
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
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
import app.luna.chess.core.model.Side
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

    @Test fun piecesAheadAndLocalGames() {
        for ((mode, name) in listOf(ThemeMode.DARK to "dark", ThemeMode.LIGHT to "light")) {
            val fake = FakeAppContainer(FakeLuna(Dispatchers.Main, stepMillis = 0), chessBinding = ChessBinding.COACH)
            runBlocking {
                fake.reviews.savePlayed(null, "[White \"You\"]\n[Black \"Luna · Level 4\"]\n[Date \"2026.12.31\"]\n[Result \"1-0\"]\n\n1. e4 d5 2. exd5 Qxd5 3. Nc3 Qe5+ 4. Be2 Bg4 5. d4 Bxe2 6. Ngxe2 Qe4 7. Nxe4 1-0", Side.WHITE)
                fake.reviews.savePlayed(null, "[White \"Maia 1500\"]\n[Black \"You\"]\n[Date \"2026.12.31\"]\n\n1. e4 e5 *", Side.BLACK)
            }
            shown.value = fake to mode
            if (mode == ThemeMode.DARK) ui.setContent { shown.value?.let { (c, m) -> androidx.compose.runtime.key(c) { CompositionLocalProvider(LocalAppContainer provides c) { LunaTheme(m) { LunaApp() } } } } }
            until("Depth 18"); tab("Games"); until("Tap a game")
            assertTrue(ui.onAllNodesWithText("Level 4", substring = true).fetchSemanticsNodes().isEmpty())
            ui.onNodeWithText("Local games").performClick(); until("not finished"); shot("games-local-$name")
            ui.onNodeWithText("Level 4", substring = true).performClick(); until("Reviewed by Stockfish")
            ui.onNodeWithContentDescription("Last move").performClick(); ui.waitForIdle()
            ui.onNodeWithContentDescription("White: queen more, 9 points ahead").assertExists(); shot("advantage-$name")
            shown.value = null; ui.waitForIdle()
        }
    }

    @Test fun piecesAheadFitTheStrip() {
        val boards = listOf("4k3/8/8/8/8/8/PPPPPPPP/RNBQKBNR", "q3k3/8/8/8/8/8/1PPP4/R3KB2", "4kn2/ppp5/8/8/8/8/P7/2B1K3")
        ui.setContent {
            LunaTheme(ThemeMode.LIGHT) {
                androidx.compose.material3.Surface {
                    androidx.compose.foundation.layout.Column {
                        for (b in boards) for (side in Side.entries) app.luna.chess.ui.common.PlayerStrip(
                            side, "A_rather_long_username_here", "1290 · 66.7% accuracy · Result 1-0",
                            board = b.replace("/", "").flatMap { c -> if (c.isDigit()) List(c.digitToInt()) { null } else listOf(app.luna.chess.core.model.Piece.fromFenChar(c)) },
                        )
                    }
                }
            }
        }
        for (points in listOf("+39", "+2", "+2")) assertTrue(ui.onAllNodesWithContentDescription("${points.drop(1)} points ahead", substring = true).fetchSemanticsNodes().isNotEmpty())
        shot("advantage-strips")
    }
    private val shown = androidx.compose.runtime.mutableStateOf<Pair<AppContainer, ThemeMode>?>(null)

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
