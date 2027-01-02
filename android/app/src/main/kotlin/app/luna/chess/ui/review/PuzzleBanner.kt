@file:OptIn(ExperimentalFoundationApi::class)

package app.luna.chess.ui.review

import android.animation.ValueAnimator
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import app.luna.chess.ui.common.Button
import app.luna.chess.ui.theme.LunaTheme
import kotlin.math.ceil

/** Making puzzles (the deck's cards) from the mistakes of the game on screen. */
sealed interface PuzzleMaking {
    data object Idle : PuzzleMaking
    data object Working : PuzzleMaking
    /** [had]: positions the deck had already, from this game or another. */
    data class Made(val created: Int, val had: Int) : PuzzleMaking
    data class Failed(val why: String?) : PuzzleMaking
}

/** What the cloud says. */
internal fun cloudText(p: PuzzleMaking): String = when (p) {
    PuzzleMaking.Idle -> "Create puzzles from this game"
    PuzzleMaking.Working -> "Looking for mistakes to practise…"
    is PuzzleMaking.Made -> when {
        p.created > 0 -> "Done! ${p.created} new puzzle${if (p.created == 1) "" else "s"} to solve" + if (p.had > 0) ", and ${p.had} you had already" else ""
        p.had > 0 -> "You already have the puzzles from this game"
        else -> "No mistakes to learn from here, so no puzzles"
    }
    is PuzzleMaking.Failed -> "That did not work" + (p.why?.let { ": $it" } ?: ". Please try again")
}

private enum class Mood { HAPPY, BUSY, PROUD, SORRY }

/** A puzzle piece whose cloud says what happens, next to the button that makes the puzzles and then opens them. */
@Composable
fun PuzzleBanner(puzzles: PuzzleMaking, onCreate: () -> Unit, onOpen: () -> Unit, modifier: Modifier = Modifier) {
    val moving = remember { ValueAnimator.areAnimatorsEnabled() }
    val float = if (moving) rememberInfiniteTransition(label = "cloud").animateFloat(-1f, 1f, infiniteRepeatable(tween(1500), RepeatMode.Reverse), label = "cloud") else remember { mutableFloatStateOf(0f) }
    val pop = remember { Animatable(1f) }
    val view = remember { BringIntoViewRequester() }
    var shown by remember { mutableStateOf(puzzles) }
    LaunchedEffect(puzzles) {
        if (shown == puzzles) return@LaunchedEffect
        shown = puzzles
        // The button can be at the edge of the small tools area, and the answer must not appear below it.
        if (puzzles != PuzzleMaking.Idle) view.bringIntoView()
        if (moving) { pop.snapTo(0.9f); pop.animateTo(1f, spring(Spring.DampingRatioMediumBouncy, Spring.StiffnessMediumLow)) }
    }

    val button: (@Composable (Modifier) -> Unit)? = when (puzzles) {
        PuzzleMaking.Idle, PuzzleMaking.Working -> { m ->
            Button(onCreate, m, enabled = puzzles == PuzzleMaking.Idle, colors = ButtonDefaults.filledTonalButtonColors(), contentPadding = TIGHT) {
                Text(if (puzzles == PuzzleMaking.Idle) "Create puzzles" else "Creating…")
            }
        }
        is PuzzleMaking.Made -> if (puzzles.created + puzzles.had == 0) null else { m -> Button(onOpen, m, contentPadding = TIGHT) { Text("Open puzzles") } }
        is PuzzleMaking.Failed -> { m -> Button(onCreate, m, colors = ButtonDefaults.filledTonalButtonColors(), contentPadding = TIGHT) { Text("Try again") } }
    }
    val mood = when (puzzles) {
        PuzzleMaking.Idle -> Mood.HAPPY
        PuzzleMaking.Working -> Mood.BUSY
        is PuzzleMaking.Made -> Mood.PROUD
        is PuzzleMaking.Failed -> Mood.SORRY
    }
    BoxWithConstraints(modifier.fillMaxWidth().bringIntoViewRequester(view)) {
        // With large text the button goes below, or the cloud would be a column of single words.
        val beside = maxWidth / LocalDensity.current.fontScale >= 320.dp
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PuzzlePiece(mood, float)
                Cloud(cloudText(puzzles), Modifier.weight(1f).padding(start = 10.dp).graphicsLayer { translationY = float.value * 2.dp.toPx(); scaleX = pop.value; scaleY = pop.value })
                if (beside) button?.invoke(Modifier)
            }
            if (!beside) button?.invoke(Modifier.fillMaxWidth())
        }
    }
}

private val TIGHT = PaddingValues(horizontal = 16.dp, vertical = 8.dp)

// The drawing keeps its colours in both themes, like a sticker.
private val Ink = Color(0xFF24212E)
private val Piece = Color(0xFFFFC53D)
private val Cheek = Color(0xFFFF8A65)

@Composable
private fun Cloud(text: String, modifier: Modifier) {
    val fill = if (MaterialTheme.colorScheme.background.luminance() < 0.5f) Color(0xFFE6E0FF) else Color.White
    Box(modifier.drawBehind { cloud(fill) }.padding(horizontal = 14.dp, vertical = 11.dp), contentAlignment = Alignment.Center) {
        Text(
            text, color = Ink, style = MaterialTheme.typography.bodySmall.copy(lineBreak = LineBreak.Heading), fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
    }
}

/** Puffs all around the text, and two small ones on the way to whoever is speaking. Drawn first in ink and a bit larger, which leaves one outline around them all. */
private fun DrawScope.cloud(fill: Color) {
    val r = 8.dp.toPx()
    val edge = r * 1.25f
    val inner = Rect(edge, edge, size.width - edge, size.height - edge)
    val tall = size.height
    val puffs = buildList {
        val across = ceil(inner.width / (r * 1.6f)).toInt().coerceAtLeast(2)
        for (i in 0..across) {
            val x = inner.left + inner.width * i / across
            add(Offset(x, inner.top) to if (i % 2 == 0) r else edge)
            add(Offset(x, inner.bottom) to if (i % 2 == 0) edge else r)
        }
        val down = ceil(inner.height / (r * 1.6f)).toInt().coerceAtLeast(1)
        for (i in 1 until down) {
            val y = inner.top + inner.height * i / down
            add(Offset(inner.left, y) to edge); add(Offset(inner.right, y) to edge)
        }
        add(Offset(-5.dp.toPx(), tall * 0.6f) to 3.dp.toPx())
        add(Offset(-12.5.dp.toPx(), tall * 0.66f) to 1.5.dp.toPx())
    }
    val line = 1.5.dp.toPx()
    for ((c, radius) in puffs) { drawCircle(Ink, radius + line, c); drawCircle(Ink, radius + line, c + Offset(0f, line)) }
    for ((c, radius) in puffs) drawCircle(fill, radius, c)
    drawRect(fill, inner.topLeft, inner.size)
}

/** Drawn on a field of 48 by 48. [float] goes from -1 to 1 and back; the piece rocks with it while it is busy. */
@Composable
private fun PuzzlePiece(mood: Mood, float: State<Float>) {
    val body = remember {
        fun circle(x: Float, y: Float, r: Float) = Path().apply { addOval(Rect(Offset(x, y), r)) }
        val square = Path().apply { addRoundRect(RoundRect(Rect(5f, 15f, 37f, 46f), CornerRadius(6f))) }
        val knobs = Path.combine(PathOperation.Union, circle(21f, 11f, 6.5f), circle(40.5f, 30f, 6.5f))
        Path.combine(PathOperation.Difference, Path.combine(PathOperation.Union, square, knobs), circle(4f, 31f, 4.5f))
    }
    Canvas(Modifier.size(44.dp).graphicsLayer { rotationZ = if (mood == Mood.BUSY) float.value * 9f else -4f }) {
        scale(size.width / 48f, Offset.Zero) {
            val pen = Stroke(2f, cap = StrokeCap.Round, join = StrokeJoin.Round)
            drawPath(body, Piece)
            drawPath(body, Ink, style = pen)
            drawCircle(Cheek, 2.4f, Offset(12.5f, 34.5f), alpha = 0.7f); drawCircle(Cheek, 2.4f, Offset(31.5f, 34.5f), alpha = 0.7f)
            for (x in listOf(16.5f, 27.5f)) when (mood) {
                Mood.PROUD -> drawArc(Ink, 200f, 140f, false, Offset(x - 3f, 26f), Size(6f, 6f), style = pen)
                else -> {
                    drawOval(Ink, Offset(x - 2.3f, 25f), Size(4.6f, 6.4f))
                    drawCircle(Color.White, 1.1f, Offset(x + if (mood == Mood.BUSY) float.value * 1.1f else 0.8f, 26.8f))
                }
            }
            when (mood) {
                Mood.BUSY -> drawCircle(Ink, 1.9f, Offset(22f, 37f))
                Mood.SORRY -> drawArc(Ink, 205f, 130f, false, Offset(18f, 36f), Size(8f, 6f), style = pen)
                else -> drawArc(Ink, 20f, 140f, false, Offset(17.5f, 32f), Size(9f, 7.5f), style = pen)
            }
        }
    }
}

@Preview(showBackground = true, widthDp = 387)
@Composable
private fun PuzzleBannerPreview() = LunaTheme {
    Column(Modifier.padding(12.dp), Arrangement.spacedBy(12.dp)) {
        for (p in listOf(PuzzleMaking.Idle, PuzzleMaking.Working, PuzzleMaking.Made(3, 1), PuzzleMaking.Made(0, 0), PuzzleMaking.Failed(null))) PuzzleBanner(p, {}, {})
    }
}
