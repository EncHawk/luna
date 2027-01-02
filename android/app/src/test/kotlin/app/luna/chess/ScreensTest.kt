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
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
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
import kotlinx.coroutines.flow.first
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
        assertTrue("Train is Daily and Deck", ui.onAllNodesWithText("Guess").fetchSemanticsNodes().isEmpty())
        ui.onNodeWithContentDescription("More actions").performClick(); ui.onNodeWithText("Practise this card with hints").performClick(); until("Hint 1"); shot("learn-dark")
        tab("Play"); until("Start game"); ui.onNodeWithText("New game").assertDoesNotExist(); ui.onNodeWithText("Random").performClick(); shot("play-dark")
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

    @Test fun hintsAndMovesInAGame() {
        ui.setContent { screen.value() }
        for ((mode, name) in listOf(ThemeMode.DARK to "dark", ThemeMode.LIGHT to "light")) {
            val fake = FakeAppContainer(FakeLuna(Dispatchers.Main, stepMillis = 0), chessBinding = ChessBinding.COACH)
            val vm = app.luna.chess.ui.play.PlayViewModel(fake)
            screen.value = { androidx.compose.runtime.key(mode) { CompositionLocalProvider(LocalAppContainer provides fake) { LunaTheme(mode) { androidx.compose.material3.Surface { app.luna.chess.ui.play.PlayScreen(vm, app.luna.chess.nav.LunaNavigator({ _, _ -> }, {})) } } } } }
            until("Start game"); ui.onNodeWithText("Start game").performScrollTo().performClick()
            until("Hint · 6"); ui.onNodeWithText("Hint · 6").performClick(); until("Hint · 5"); shot("play-hint-$name")
            ui.onNodeWithText("Hint · 5").performClick(); until("Hint · 4"); shot("play-hint-2-$name")
            ui.onNodeWithText("Move · 3").performClick(); until("Luna: "); ui.onNodeWithText("Move · 2").assertExists(); shot("play-move-$name")
        }
    }

    @Test fun aNewCriticalMomentGlows() {
        val sample = FakeAppContainer(FakeLuna(Dispatchers.Default, stepMillis = 0), chessBinding = ChessBinding.COACH)
        val whole = runBlocking { sample.reviews.startReview("sample-learner").let { id -> sample.reviews.review(id).first { !it.running } } }
        val error = whole.plies.indexOfFirst { it.isCritical }
        fun upTo(n: Int) = whole.copy(status = app.luna.chess.core.ReviewStatus.RUNNING, done = n, plies = whole.plies.take(n))
        ui.setContent { screen.value() }
        for ((mode, name) in listOf(ThemeMode.DARK to "dark", ThemeMode.LIGHT to "light")) {
            val live = kotlinx.coroutines.flow.MutableStateFlow(upTo(error))
            val fake = object : AppContainer by sample { override val reviews = object : app.luna.chess.core.ReviewRepository by sample.reviews { override fun review(reviewId: String) = live } }
            val vm = app.luna.chess.ui.review.ReviewViewModel(fake, androidx.lifecycle.SavedStateHandle(mapOf("reviewId" to whole.id)))
            screen.value = { androidx.compose.runtime.key(mode) { CompositionLocalProvider(LocalAppContainer provides fake) { LunaTheme(mode) { androidx.compose.material3.Surface { app.luna.chess.ui.review.ReviewScreen(vm, app.luna.chess.nav.LunaNavigator({ _, _ -> }, {})) } } } } }
            until("running · $error/"); ui.onNode(androidx.compose.ui.test.hasStateDescription("New")).assertDoesNotExist()
            live.value = upTo(error + 1); ui.waitUntil(10_000) { vm.state.value.newMoments }; ui.waitForIdle()
            val chip = ui.onNode(androidx.compose.ui.test.hasStateDescription("New")); chip.assertExists()
            ui.mainClock.autoAdvance = false; ui.mainClock.advanceTimeBy(850); shot("moment-glow-$name"); ui.mainClock.autoAdvance = true
            chip.performClick(); ui.waitForIdle()
            ui.onNode(androidx.compose.ui.test.hasStateDescription("New")).assertDoesNotExist(); shot("moment-open-$name")
        }
    }
    private val screen = androidx.compose.runtime.mutableStateOf<@androidx.compose.runtime.Composable () -> Unit>({})

    @Test fun aSideLineIsGraded() {
        val fake = FakeAppContainer(FakeLuna(Dispatchers.Main, stepMillis = 0), chessBinding = ChessBinding.COACH)
        val id = runBlocking { fake.reviews.startReview("sample-learner") }
        val vm = app.luna.chess.ui.review.ReviewViewModel(fake, androidx.lifecycle.SavedStateHandle(mapOf("reviewId" to id)))
        ui.setContent { CompositionLocalProvider(LocalAppContainer provides fake) { LunaTheme(ThemeMode.DARK) { androidx.compose.material3.Surface { app.luna.chess.ui.review.ReviewScreen(vm, app.luna.chess.nav.LunaNavigator({ _, _ -> }, {})) } } } }
        until("Reviewed by Stockfish")
        ui.runOnUiThread { vm.select(5); vm.playOnBoard("a7a6") }; ui.waitUntil(10_000) { vm.state.value.verdict != null }
        until("a6 · "); until("Best "); shot("review-side-line")
        ui.onNodeWithText("Engine lines").performScrollTo().performClick(); until("side line"); shot("review-side-line-lines")
    }

    @Test fun analyzeFromHereOpensThatPositionWithItsGame() {
        val fake = FakeAppContainer(FakeLuna(Dispatchers.Main, stepMillis = 0), chessBinding = ChessBinding.COACH)
        runBlocking { fake.reviews.savePlayed(null, "[White \"You\"]\n[Black \"Level 4\"]\n[Result \"1-0\"]\n\n1. e4 d5 2. exd5 Qxd5 3. Nc3 Qe5+ 4. Be2 1-0", Side.WHITE) }
        fun strip(vararg sans: String) = sans.forEach { ui.onAllNodesWithText(it, substring = true).onFirst().assertExists() }
        fun gone(san: String) = assertTrue(san, ui.onAllNodesWithText(san, substring = true).fetchSemanticsNodes().isEmpty())
        fun next() { ui.onNodeWithContentDescription("Next move").performClick(); ui.waitForIdle() }
        fun analyzeFromHere() { ui.onNodeWithContentDescription("More actions").performClick(); ui.onNodeWithText("Analyze from here").performScrollTo().performClick(); until("Depth 18") }
        fun openGame() { tab("Games"); until("Tap a game"); ui.onNodeWithText("Local games").performClick(); ui.onNodeWithText("Level 4", substring = true).performClick(); until("Reviewed by Stockfish") }
        open(fake, ThemeMode.DARK); until("Depth 18"); gone("exd5")

        openGame(); repeat(3) { next() }; analyzeFromHere()
        strip("exd5", "Be2"); shot("analyze-from-review")
        ui.onNodeWithContentDescription("White: pawn more, 1 point ahead").assertExists()
        // The analysis is still there after a look at another tab.
        next(); ui.onNodeWithContentDescription("White: pawn more, 1 point ahead").assertDoesNotExist()
        tab("Play"); until("Start game"); tab("Analyze"); until("Depth 18"); strip("Be2")
        ui.onNodeWithContentDescription("White: pawn more, 1 point ahead").assertDoesNotExist()
        // The same position again starts from that position again.
        openGame(); repeat(3) { next() }; analyzeFromHere()
        ui.onNodeWithContentDescription("White: pawn more, 1 point ahead").assertExists()
    }

    private fun tapSquare(name: String) {
        ui.onNode(androidx.compose.ui.test.hasContentDescription("Chess board", substring = true)).performTouchInput {
            val size = width / 8f
            click(androidx.compose.ui.geometry.Offset((name[0] - 'a' + 0.5f) * size, ('8' - name[1] + 0.5f) * size))
        }
        ui.waitForIdle()
    }

    /** From Play's first page to the review of a game of one move, as White. */
    private fun playAndReview() {
        ui.onNodeWithText("White").performScrollTo().performClick()
        ui.onNodeWithText("Start game").performScrollTo().performClick(); until("Your move")
        tapSquare("e2"); tapSquare("e4"); until("Your move")
        ui.onNodeWithText("Resign").performClick(); until("You lost")
        ui.onNodeWithText("Review").performClick(); until("Reviewed by Stockfish")
    }

    @Test fun thePlayTabLeavesTheReviewOfAGame() {
        open(FakeAppContainer(FakeLuna(Dispatchers.Main, stepMillis = 0), chessBinding = ChessBinding.COACH), ThemeMode.DARK)
        tab("Play"); until("Start game"); playAndReview()
        tab("Play"); until("You lost")
        assertTrue(ui.onAllNodesWithText("Reviewed by Stockfish", substring = true).fetchSemanticsNodes().isEmpty())
        // Switching tabs still keeps the game on the board.
        tab("Games"); until("Tap a game"); tab("Play"); until("You lost")
    }

    @Test fun theReviewOfAPlayedGameStartsANewOne() {
        val fake = FakeAppContainer(FakeLuna(Dispatchers.Main, stepMillis = 0), chessBinding = ChessBinding.COACH)
        val unfinished = "[White \"You\"]\n[Black \"Level 7\"]\n\n1. d4 d5 *"
        runBlocking { fake.reviews.savePlayed(null, unfinished, Side.WHITE) }
        val mode = androidx.compose.runtime.mutableStateOf(ThemeMode.DARK)
        ui.setContent { CompositionLocalProvider(LocalAppContainer provides fake) { LunaTheme(mode.value) { LunaApp() } } }
        tab("Play"); until("Start game"); playAndReview()
        // In sight without scrolling.
        ui.onNodeWithText("Start new game").assertIsDisplayed(); shot("review-new-game-dark")
        mode.value = ThemeMode.LIGHT; shot("review-new-game-light")
        ui.onNodeWithText("Start new game").performClick(); until("Start game")
        ui.onNodeWithText("Start game").performScrollTo().performClick(); until("Your move"); until("Hint · 6")
        // Going back does not return to the old review.
        ui.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }; until("Depth 18")
        // A game that was left and a game from elsewhere have no such button.
        val imported = fake.reviews.games.value.first { it.source != app.luna.chess.core.GameSource.LOCAL }.white
        for ((filter, name) in listOf("Local games" to "Level 7", "Imported" to imported)) {
            tab("Games"); until("Tap a game"); ui.onAllNodesWithText(filter).onFirst().performClick(); ui.onAllNodesWithText(name, substring = true).onFirst().performScrollTo().performClick(); until("Reviewed by Stockfish")
            ui.onNodeWithText("Start new game").assertDoesNotExist()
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

    @Test fun aQuickReviewWhileTheFullOneIsMade() {
        val fake = FakeAppContainer(FakeLuna(Dispatchers.Main, stepMillis = 5_000), chessBinding = ChessBinding.COACH)
        // So slow that the reviews stand still unless this moves the clock.
        fun later(text: String, millis: Long = 20) = ui.waitUntil(10_000) { shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(millis)); ui.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }
        open(object : AppContainer by fake { override val cloud = true }, ThemeMode.DARK)
        later("Depth 18", 5_000); tab("Games"); later("Tap a game")
        ui.onAllNodesWithText("sample", substring = true, ignoreCase = true).onLast().performClick()
        later("Quick review now"); shot("quick-offer")
        ui.onNodeWithText("Quick review now").assertIsDisplayed()
        ui.onNodeWithText("Quick review now").performClick()
        later("Quick review by Stockfish"); later("Full review ·"); shot("quick-reading")
        assertEquals(0, ui.onAllNodesWithText("Quick review now").fetchSemanticsNodes().size)
        later("The full review is ready.", 1_000); shot("quick-full-ready")
        ui.onNodeWithText("Show it").performScrollTo().performClick(); later("Reviewed by Stockfish")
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
