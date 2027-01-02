package app.luna.chess

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import app.luna.chess.core.model.Score
import app.luna.chess.core.model.Side
import app.luna.chess.ui.board.EvalBar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs

/** The bar as drawn, frame by frame. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w411dp-h891dp-420dpi")
class EvalBarTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()
    private val score = mutableStateOf<Score?>(Score(null, -1))
    private val loading = mutableStateOf(false)

    /** White's share of the bar. */
    private fun white(): Float {
        val v = ui.activity.window.decorView.findViewById<android.view.ViewGroup>(android.R.id.content)
        val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888).also { v.draw(Canvas(it)) }
        val h = (400 * ui.density.density).toInt()
        return (0 until h).count { y -> b.getPixel(3, y) == 0xFFF2F0EA.toInt() } / h.toFloat()
    }

    private fun show() {
        ui.mainClock.autoAdvance = false
        ui.setContent { Box(Modifier.height(400.dp)) { EvalBar(score.value, Side.WHITE, loading = loading.value) } }
        ui.mainClock.advanceTimeBy(100)
    }

    private fun frames(n: Int) = List(n) { ui.mainClock.advanceTimeByFrame(); white() }

    @Test fun aJumpingScoreMovesTheBarAtOneSpeed() {
        show(); assertEquals(0f, white(), 0.01f)
        // From lost to equal to winning, with the score changing on the way as in a search.
        val seen = ArrayList<Float>()
        for (cp in listOf(0, 40, 10, 300, 540, 520, 560, 550)) { score.value = Score(cp, null); seen += frames(15) }
        val steps = seen.zipWithNext { a, b -> b - a }.drop(2).dropLast(15)
        val perFrame = 16f / 2000
        assertTrue("$steps", steps.all { abs(it - perFrame) < 0.003f })
        frames(20); assertEquals((Score(550, null).winPct / 100).toFloat(), white(), 0.01f)
    }

    @Test fun betweenTwoMovesTheBarWaits() {
        score.value = Score(300, null); show()
        val at = white(); assertTrue(at > 0.7f)
        loading.value = true; score.value = null
        assertTrue(frames(30).all { it == at })
        loading.value = false; frames(60); assertEquals(0.5f, white(), 0.01f)
    }
}
