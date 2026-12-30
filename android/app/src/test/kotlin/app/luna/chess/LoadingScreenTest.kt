package app.luna.chess

import android.animation.ValueAnimator
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import app.luna.chess.di.Startup
import app.luna.chess.ui.loading.CIRCUIT
import app.luna.chess.ui.loading.LoadingGate
import app.luna.chess.ui.loading.LoadingScreen
import app.luna.chess.ui.theme.LunaTheme
import kotlinx.coroutines.flow.MutableStateFlow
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
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w411dp-h891dp-420dpi")
class LoadingScreenTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    private fun save(name: String, width: Int, height: Int, draw: (Canvas) -> Unit) {
        val dir = File(System.getProperty("luna.screenshots") ?: return).apply { mkdirs() }
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { draw(Canvas(it)) }
        File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
    private fun shown(text: String) = ui.onNodeWithText(text, substring = true).assertIsDisplayed()
    private fun gone(text: String) = ui.onNodeWithText(text, substring = true).assertDoesNotExist()

    @Test fun `stays until settings and Stockfish are ready`() {
        val startup = MutableStateFlow(Startup.SETTINGS)
        ui.mainClock.autoAdvance = false
        ui.setContent { LunaTheme { LoadingGate(startup) { Text("the app") } } }
        ui.mainClock.advanceTimeBy(300); shown("Setting up"); gone("the app")
        startup.value = Startup.ENGINE
        ui.mainClock.advanceTimeBy(1_500); shown("Waking Stockfish"); gone("the app")
        startup.value = Startup.READY
        ui.mainClock.advanceTimeBy(2_200); shown("the app"); gone("Knightly")
    }

    @Test fun `a start-up that hangs does not lock the player out`() {
        ui.mainClock.autoAdvance = false
        ui.setContent { LunaTheme { LoadingGate(MutableStateFlow(Startup.ENGINE)) { Text("the app") } } }
        ui.mainClock.advanceTimeBy(9_000); shown("first start takes"); gone("the app")
        ui.mainClock.advanceTimeBy(2_500); shown("the app")
    }

    @Test fun `an app still in memory opens at once`() {
        ui.setContent { LunaTheme { LoadingGate(MutableStateFlow(Startup.READY)) { Text("the app") } } }
        shown("the app"); gone("Knightly")
    }

    @Test fun `the knight only makes knight's moves and never lands on the moon`() {
        assertEquals(8, CIRCUIT.toSet().size); assertFalse(1 to 1 in CIRCUIT)
        CIRCUIT.indices.forEach { i ->
            val (a, b) = CIRCUIT[i] to CIRCUIT[(i + 1) % CIRCUIT.size]
            assertEquals(setOf(1, 2), setOf(abs(a.first - b.first), abs(a.second - b.second)))
        }
    }

    @Test fun `the moon opens onto the app`() {
        val startup = MutableStateFlow(Startup.ENGINE)
        var finished = false
        ui.mainClock.autoAdvance = false
        ui.setContent { LunaTheme { LoadingGate(startup, onDone = { finished = true }) { Box(Modifier.fillMaxSize().background(Color.White)) { Text("the app") } } } }
        ui.mainClock.advanceTimeBy(1_500); startup.value = Startup.READY
        ui.mainClock.advanceTimeUntil(3_000) { ui.onAllNodesWithText("the app").fetchSemanticsNodes().isNotEmpty() }
        repeat(6) { i -> ui.mainClock.advanceTimeBy(80); ui.activity.window.decorView.let { v -> save("open-$i", v.width, v.height, v::draw) } }
        ui.mainClock.advanceTimeBy(300); assertTrue(finished); gone("Knightly"); shown("the app")
    }

    @Test fun `with animations off it stands still and still opens`() {
        ValueAnimator::class.java.getMethod("setDurationScale", Float::class.javaPrimitiveType).invoke(null, 0f)
        try {
            val startup = MutableStateFlow(Startup.ENGINE)
            ui.mainClock.autoAdvance = false
            ui.setContent { LunaTheme { LoadingGate(startup) { Text("the app") } } }
            ui.mainClock.advanceTimeBy(100); shown("Knightly"); shown("Waking Stockfish")
            startup.value = Startup.READY
            ui.mainClock.advanceTimeBy(2_000); shown("the app"); gone("Knightly")
        } finally { ValueAnimator::class.java.getMethod("setDurationScale", Float::class.javaPrimitiveType).invoke(null, 1f) }
    }

    @Test fun pictures() {
        ui.mainClock.autoAdvance = false
        ui.setContent { LunaTheme { LoadingScreen(Startup.ENGINE, startSlow = true) } }
        fun frame(name: String) = ui.activity.window.decorView.let { v -> save(name, v.width, v.height, v::draw) }
        var at = 0
        for (moment in listOf(64, 160, 208, 256, 304, 400, 512, 640, 896, 944, 992, 1056, 1200, 1504, 3040)) {
            ui.mainClock.advanceTimeBy((moment - at).toLong()); at = moment
            frame("start-%04d".format(moment))
        }
        ui.mainClock.advanceTimeBy(1_000); shown("Knightly"); frame("loading")
        val icon = ui.activity.getDrawable(R.mipmap.ic_launcher)!!
        save("logo-icon", 432, 432) { icon.setBounds(0, 0, 432, 432); icon.draw(it) }
        val mark = ui.activity.getDrawable(R.drawable.luna_mark)!!
        save("logo-mark", 192, 192) { it.drawColor(android.graphics.Color.DKGRAY); mark.setBounds(24, 24, 168, 168); mark.draw(it) }
    }
}
