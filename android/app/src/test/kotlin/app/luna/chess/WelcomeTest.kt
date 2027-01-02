package app.luna.chess

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import app.luna.chess.core.DailyState
import app.luna.chess.core.FollowedPlayer
import app.luna.chess.core.GameSite
import app.luna.chess.core.fake.FakeLuna
import app.luna.chess.di.AppContainer
import app.luna.chess.di.FakeAppContainer
import app.luna.chess.di.LocalAppContainer
import app.luna.chess.ui.welcome.Demo
import app.luna.chess.ui.welcome.DemoPlayer
import app.luna.chess.ui.welcome.DemoTiming
import app.luna.chess.ui.welcome.WelcomeCard
import app.luna.chess.ui.welcome.WelcomeGate
import app.luna.chess.ui.welcome.WelcomeViewModel
import app.luna.chess.ui.welcome.Mood
import app.luna.chess.ui.welcome.talkingKnight
import androidx.compose.foundation.Canvas as Draw
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.foundation.background
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.advanceUntilIdle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.IOException

/** The welcome cards from the first swipe to the app, on phones of several shapes. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w411dp-h891dp-420dpi")
class WelcomeTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()
    private val daily = ScriptedDaily().apply { state.value = DailyState() }
    private val fake = FakeAppContainer(FakeLuna(Dispatchers.Main, stepMillis = 0))

    private fun shot(name: String) {
        ui.waitForIdle()
        val dir = File(System.getProperty("luna.screenshots") ?: return).apply { mkdirs() }
        val view = ui.activity.window.decorView
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bitmap))
        File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
    private fun shows(text: String) = ui.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
    private fun until(text: String) = ui.waitUntil(10_000) { shows(text) }
    private fun press(text: String) { until(text); ui.onNodeWithText(text).performClick(); ui.waitForIdle() }
    private fun open() = ui.setContent {
        CompositionLocalProvider(LocalAppContainer provides object : AppContainer by fake { override val daily = this@WelcomeTest.daily }) { WelcomeGate { Text("The app") } }
    }

    @Test fun allCardsAndBothNames() {
        daily.onFollow = { p -> if (p.username == "nobody") throw IllegalArgumentException("No player called nobody on ${p.site.label}"); daily.state.update { it.copy(players = it.players + p) } }
        open()
        until("Chess that learns from you"); until("Hi, I'm Knightly!"); shot("welcome-1-hello")
        press("Let's go")
        for (card in WelcomeCard.entries.filter { it.clip != null }) {
            ui.waitUntil(10_000) { ui.onAllNodesWithContentDescription("Demo: ${card.title}").fetchSemanticsNodes().isNotEmpty() }
            card.steps.forEachIndexed { i, step -> ui.onNodeWithText(step).performScrollTo().performClick().assertIsSelected(); shot("welcome-${card.clip}-${i + 1}") }
            press("Next")
        }
        until("What do they call you"); shot("welcome-4-names")
        ui.onNodeWithText("Connect").assertIsNotEnabled()
        ui.onNodeWithText("Lichess username").performTextInput("luna-learner")
        ui.onNodeWithText("Chess.com username").performTextInput("nobody")
        ui.onNodeWithText("Connect").assertIsEnabled()
        press("Connect"); until("No player called nobody"); until("Connected on Lichess"); until("that didn't work"); shot("welcome-4-wrong")
        ui.onNodeWithText("nobody").performTextInput("2")
        val typed = ui.onAllNodesWithText("nobody", substring = true).fetchSemanticsNodes().size
        assertTrue(typed > 0)
        press("Connect"); until("New puzzles while you're away"); until("I'm on your games already"); shot("welcome-5-watch")
        assertEquals(setOf(GameSite.LICHESS, GameSite.CHESSCOM), daily.state.value.players.map { it.site }.toSet())
        press("Not now"); until("The app")
        assertTrue(File(RuntimeEnvironment.getApplication().noBackupFilesDir, "welcome-seen").exists())
    }

    /** The recording and the cards belong together: every step is shown, and every picture is there. */
    @Test fun everyStepHasItsPictures() {
        val assets = RuntimeEnvironment.getApplication().assets
        val script = assets.open("tour/tour.txt").bufferedReader().readText()
        for (card in WelcomeCard.entries.filter { it.clip != null }) {
            val film = DemoTiming.read(script, card.clip!!)
            assertEquals(card.steps.indices.toList(), film.frames.map { it.step }.distinct())
            film.frames.forEach { f -> assets.open("tour/${f.file}").close(); assertTrue("$f", f.x in 0f..1f && f.y in 0f..1f) }
            assertTrue("${card.clip} takes ${film.length}", film.length in 5_000f..16_000f)
            card.steps.indices.forEach { assertEquals(it, film.frames[film.index(film.startOf(it))].step) }
            film.frames.indices.forEach { i -> val end = film.starts.getOrElse(i + 1) { film.length } - 1; val at = film.cursor(end); assertEquals(film.frames[i].x, at.x, 0.001f); assertEquals(film.frames[i].y, at.y, 0.001f) }
        }
    }

    /** Moments of a film as the player sees them: on the way, at the tap, and just after it. */
    @Test fun theCameraFollowsTheCursor() {
        val demo = Demo(DemoTiming.read(ui.activity.assets.open("tour/tour.txt").bufferedReader().readText(), "review"))
        demo.timing.frames.forEach { f -> demo.pictures[f.file] = android.graphics.BitmapFactory.decodeStream(ui.activity.assets.open("tour/${f.file}")).asImageBitmap() }
        val times = listOf(1, 2, 3).flatMap { i -> val at = demo.timing.starts[i]; listOf(at - 100, at + 80, at + 450) }
        ui.setContent { Column { times.chunked(3).forEach { row -> Row { row.forEach { t -> DemoPlayer(remember { Demo(demo.timing).also { it.time = t; it.pictures.putAll(demo.pictures) } }, "$t", { 3_000f }, Modifier.size(136.dp, 200.dp)) } } } } }
        shot("welcome-film")
    }

    @Test fun theKeyboardsDoneConnects() {
        open(); press("Skip"); until("Where do you play?")
        ui.onNodeWithText("Chess.com username").performTextInput("luna-learner")
        ui.onNodeWithText("Chess.com username").performImeAction()
        until("New puzzles while you're away"); assertEquals("luna-learner", daily.state.value.players.single().username)
    }

    /** After an update from 0.7.0, or a new install where Android's backup brought the names back. */
    @Test fun whoFollowsSomebodySeesTheCardsOnceWithTheName() {
        File(RuntimeEnvironment.getApplication().noBackupFilesDir, "welcomed").createNewFile()
        daily.state.value = DailyState(listOf(FollowedPlayer(GameSite.LICHESS, "luna-learner")))
        open(); until("Chess that learns from you"); press("Skip"); until("luna-learner"); shot("welcome-4-known")
        press("Next"); press("Not now"); until("The app")
    }

    @Test fun whoHasSeenThemGoesStraightToTheApp() {
        File(RuntimeEnvironment.getApplication().noBackupFilesDir, "welcome-seen").createNewFile()
        open(); until("The app"); assertFalse(shows("Chess that learns"))
    }

    @Test @Config(qualifiers = "w320dp-h568dp-320dpi") fun aSmallPhone() { open(); until("Hi, I'm"); shot("welcome-small-1"); press("Let's go"); until("Maia plays"); shot("welcome-small-2"); press("Skip"); until("What do they"); shot("welcome-small-4"); press("Skip for now"); until("You rest"); shot("welcome-small-5") }
    @Test @Config(qualifiers = "w800dp-h360dp-land-420dpi") fun onItsSide() { open(); until("Hi, I'm"); shot("welcome-side-1"); press("Skip"); until("What do they"); shot("welcome-side-4") }

    @Test fun theKnightsFaces() {
        ui.setContent {
            Column(Modifier.background(Color.White)) {
                Row { listOf(0f, 0.5f, 1f).forEach { m -> Draw(Modifier.size(130.dp)) { talkingKnight(3_000f, m, 0f, 1f, Mood.CALM) } } }
                Row { Mood.entries.forEach { m -> Draw(Modifier.size(130.dp)) { talkingKnight(3_000f, 0f, 0f, 1f, m) } } }
                Row { Draw(Modifier.size(130.dp)) { talkingKnight(3_000f, 0f, 1f, 1f, Mood.CALM) }; Draw(Modifier.size(130.dp)) { talkingKnight(3_000f, 0.6f, 0f, 0.5f, Mood.CALM) } }
            }
        }
        shot("welcome-knight")
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class WelcomeViewModelTest : VmTest() {
    private val daily = ScriptedDaily().apply { state.value = DailyState() }

    @Test fun aLinkGoesToItsOwnSiteAndANameIsFollowedOnce() = test { val c = container
        val vm = WelcomeViewModel(object : AppContainer by c { override val daily = this@WelcomeViewModelTest.daily })
        vm.type(GameSite.LICHESS, "https://www.chess.com/member/luna-learner"); vm.type(GameSite.CHESSCOM, "Luna-Learner")
        vm.connect(); advanceUntilIdle()
        assertEquals(FollowedPlayer(GameSite.CHESSCOM, "luna-learner"), daily.state.value.players.single())
        assertFalse(vm.state.value.waiting); assertEquals("luna-learner", vm.state.value.player)
    }

    @Test fun oneBadNameDoesNotHoldUpTheOther() = test { val c = container
        val gate = CompletableDeferred<Unit>()
        daily.onFollow = { p -> if (p.site == GameSite.LICHESS) { gate.await(); throw IOException("No internet connection") } else daily.state.update { it.copy(players = it.players + p) } }
        val vm = WelcomeViewModel(object : AppContainer by c { override val daily = this@WelcomeViewModelTest.daily })
        vm.type(GameSite.LICHESS, "a-player"); vm.type(GameSite.CHESSCOM, "b-player")
        vm.connect(); advanceUntilIdle(); assertTrue(vm.state.value.busy)
        vm.connect(); gate.complete(Unit); advanceUntilIdle()
        val (lichess, chessCom) = GameSite.entries.map { vm.state.value.names.getValue(it) }
        assertEquals("No internet connection", lichess.error); assertEquals("a-player", lichess.text); assertFalse(vm.state.value.busy)
        assertNull(chessCom.error); assertEquals(listOf("b-player"), chessCom.connected)
        vm.type(GameSite.LICHESS, "a-player2"); assertFalse(vm.state.value.failed)
    }
}
