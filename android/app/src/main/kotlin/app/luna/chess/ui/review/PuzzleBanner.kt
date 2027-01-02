@file:OptIn(ExperimentalFoundationApi::class)

package app.luna.chess.ui.review

import android.animation.ValueAnimator
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import app.luna.chess.ui.common.Button
import app.luna.chess.ui.common.TextButton
import app.luna.chess.ui.theme.LunaTheme
import app.luna.chess.ui.welcome.Ink
import app.luna.chess.ui.welcome.Mood
import app.luna.chess.ui.welcome.talkingKnight
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.sin

/** Making puzzles (the deck's cards) from the mistakes of the game on screen. */
sealed interface PuzzleMaking {
    data object Idle : PuzzleMaking
    data object Working : PuzzleMaking
    /** [had]: positions the deck had already, from this game or another. */
    data class Made(val created: Int, val had: Int) : PuzzleMaking { val any: Boolean get() = created + had > 0 }
    data class Failed(val why: String?) : PuzzleMaking
}

/** What Knightly says; once there are puzzles, or nothing to make them from, [madeText] says it without Knightly. */
internal fun cloudText(p: PuzzleMaking): String = when (p) {
    PuzzleMaking.Idle, is PuzzleMaking.Made -> "Create puzzles from this game"
    PuzzleMaking.Working -> "Looking for mistakes to practise…"
    is PuzzleMaking.Failed -> "That did not work" + (p.why?.let { ": $it" } ?: ". Please try again")
}

internal fun madeText(p: PuzzleMaking.Made): String = when {
    p.created > 0 -> "${p.created} new puzzle${if (p.created == 1) "" else "s"} in your deck"
    p.had > 0 -> "This game’s puzzles are in your deck"
    else -> "No mistakes to learn from here, so no puzzles"
}

/** Knightly offers to make puzzles and says how it goes. As soon as they are made Knightly leaves, and one line opens them. */
@Composable
fun PuzzleBanner(puzzles: PuzzleMaking, onCreate: () -> Unit, onOpen: () -> Unit, modifier: Modifier = Modifier) {
    val view = remember { BringIntoViewRequester() }
    var shown by remember { mutableStateOf(puzzles) }
    LaunchedEffect(puzzles) {
        if (shown == puzzles) return@LaunchedEffect
        shown = puzzles
        // The button can be at the edge of the small tools area, and the answer must not appear below it.
        if (puzzles != PuzzleMaking.Idle) view.bringIntoView()
    }
    AnimatedContent(puzzles, modifier.fillMaxWidth().bringIntoViewRequester(view), contentKey = { it is PuzzleMaking.Made }, label = "puzzles") { p ->
        if (p is PuzzleMaking.Made) MadeLine(p, onOpen) else Offer(p, onCreate)
    }
}

@Composable
private fun MadeLine(made: PuzzleMaking.Made, onOpen: () -> Unit) = Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
    Text(madeText(made), Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodyMedium)
    if (made.any) TextButton(onOpen) { Text("Open puzzles") }
}

@Composable
private fun Offer(puzzles: PuzzleMaking, onCreate: () -> Unit) {
    val moving = remember { ValueAnimator.areAnimatorsEnabled() }
    val time = if (moving) rememberInfiniteTransition(label = "knightly").animateFloat(0f, ROUND, infiniteRepeatable(tween(ROUND.toInt(), easing = LinearEasing)), label = "knightly") else remember { mutableFloatStateOf(0f) }
    val pop = remember { Animatable(1f) }
    val hop = remember { Animatable(1f) }
    var said by remember { mutableStateOf(puzzles) }
    LaunchedEffect(puzzles) {
        if (said == puzzles) return@LaunchedEffect
        said = puzzles
        if (!moving) return@LaunchedEffect
        launch { hop.snapTo(0f); hop.animateTo(1f, tween(460, easing = LinearEasing)) }
        pop.snapTo(0.9f); pop.animateTo(1f, spring(Spring.DampingRatioMediumBouncy, Spring.StiffnessMediumLow))
    }
    val busy = puzzles == PuzzleMaking.Working
    val button: @Composable (Modifier) -> Unit = { m ->
        Button(onCreate, m, enabled = !busy, colors = ButtonDefaults.filledTonalButtonColors(), contentPadding = TIGHT) {
            Text(if (busy) "Creating…" else if (puzzles is PuzzleMaking.Failed) "Try again" else "Create puzzles")
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        // With large text the button goes below, or the cloud would be a column of single words.
        val beside = maxWidth / LocalDensity.current.fontScale >= 320.dp
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Canvas(Modifier.size(58.dp).semantics { contentDescription = "Knightly, the knight" }) {
                    val t = time.value
                    val mouth = if (busy && moving) abs(sin(t / 75)) * (0.45f + 0.55f * abs(sin(t / 210))) else 0f
                    val blink = (1 - abs(t % BLINK - 120f) / 90f).coerceIn(0f, 1f)
                    talkingKnight(t, mouth, blink, hop.value, if (puzzles is PuzzleMaking.Failed) Mood.PUZZLED else Mood.CALM)
                }
                Cloud(cloudText(puzzles), Modifier.weight(1f).padding(start = 8.dp).graphicsLayer { translationY = sin(2 * PI.toFloat() * time.value / 3_000f) * 2.dp.toPx(); scaleX = pop.value; scaleY = pop.value })
                if (beside) button(Modifier)
            }
            if (!beside) button(Modifier.fillMaxWidth())
        }
    }
}

private const val BLINK = 3_400f
/** Milliseconds after which the breath (2,600), the sway (3,900), the blink and the cloud (3,000) are all back at their start. */
private const val ROUND = 663_000f

private val TIGHT = PaddingValues(horizontal = 16.dp, vertical = 8.dp)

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
        add(Offset(-4.dp.toPx(), tall * 0.55f) to 3.dp.toPx())
        add(Offset(-11.dp.toPx(), tall * 0.58f) to 1.5.dp.toPx())
    }
    val line = 1.5.dp.toPx()
    for ((c, radius) in puffs) { drawCircle(Ink, radius + line, c); drawCircle(Ink, radius + line, c + Offset(0f, line)) }
    for ((c, radius) in puffs) drawCircle(fill, radius, c)
    drawRect(fill, inner.topLeft, inner.size)
}

@Preview(showBackground = true, widthDp = 387)
@Composable
private fun PuzzleBannerPreview() = LunaTheme {
    Column(Modifier.padding(12.dp), Arrangement.spacedBy(12.dp)) {
        for (p in listOf(PuzzleMaking.Idle, PuzzleMaking.Working, PuzzleMaking.Made(3, 1), PuzzleMaking.Made(0, 0), PuzzleMaking.Failed(null))) PuzzleBanner(p, {}, {})
    }
}
