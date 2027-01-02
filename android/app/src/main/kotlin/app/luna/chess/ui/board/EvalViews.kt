package app.luna.chess.ui.board

import android.animation.ValueAnimator
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import app.luna.chess.core.model.Classification
import app.luna.chess.core.model.Score
import app.luna.chess.core.model.Side
import app.luna.chess.ui.theme.LunaTheme
import app.luna.chess.ui.theme.classificationColor
import kotlin.math.roundToInt

/** The eval bar crosses its whole height in this time, and every shorter way at the same speed. */
internal const val EVAL_SWEEP_MILLIS = 2_000
/** A late frame moves the bar no further than this much time would, so it never leaps. */
private const val LONGEST_FRAME_NANOS = 34_000_000L

/** [from] moved towards [to] at the bar's one speed for [nanos]. */
internal fun evalStep(from: Float, to: Float, nanos: Long): Float {
    val step = nanos.coerceIn(0, LONGEST_FRAME_NANOS) / (EVAL_SWEEP_MILLIS * 1_000_000f)
    return if (to > from) minOf(to, from + step) else maxOf(to, from - step)
}

/**
 * Follows [target] at constant speed. Stockfish changes its mind many times a second, and an animation started anew each
 * time would stutter and change pace; here a new target only changes where the bar is heading.
 */
@Composable
private fun steady(target: Float): State<Float> {
    val shown = remember { mutableFloatStateOf(target) }
    val goal by rememberUpdatedState(target)
    LaunchedEffect(Unit) {
        snapshotFlow { goal }.collect {
            if (!ValueAnimator.areAnimatorsEnabled()) { shown.floatValue = goal; return@collect }
            if (shown.floatValue == goal) return@collect
            var last = withFrameNanos { it }
            while (shown.floatValue != goal) withFrameNanos { now -> shown.floatValue = evalStep(shown.floatValue, goal, now - last); last = now }
        }
    }
    return shown
}

/**
 * Vertical bar of White's expected score. White fills from the bottom; flips with the board. While [loading] has no score
 * yet, the bar stays where it was instead of dipping to the middle between two moves.
 */
@Composable
fun EvalBar(score: Score?, orientation: Side, modifier: Modifier = Modifier, loading: Boolean = false) {
    val held = remember { floatArrayOf(0.5f) }
    val target = if (score != null) (score.winPct / 100).toFloat() else if (loading) held[0] else 0.5f
    held[0] = target
    val pct by steady(target)
    val track = if (loading && score == null) Color(0xFF4A4B58) else Color(0xFF2B2B33)
    Canvas(
        modifier
            .width(14.dp)
            .fillMaxHeight()
            .semantics { contentDescription = "White expected score ${(target * 100).roundToInt()} percent, ${score?.label ?: "no evaluation"}" },
    ) {
        drawRect(track)
        val h = size.height * pct
        if (orientation == Side.WHITE) drawRect(Color(0xFFF2F0EA), Offset(0f, size.height - h), Size(size.width, h))
        else drawRect(Color(0xFFF2F0EA), Offset.Zero, Size(size.width, h))
        drawLine(Color(0x88C9A227), Offset(0f, size.height / 2), Offset(size.width, size.height / 2), strokeWidth = 2f)
    }
}

data class GraphPoint(val ply: Int, val whiteWin: Double, val classification: Classification?)

/** Area chart of White's expected score per ply. Tapping jumps to the nearest ply. */
@Composable
fun EvalGraph(points: List<GraphPoint>, total: Int, selectedPly: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    val currentOnSelect by rememberUpdatedState(onSelect)
    val outline = MaterialTheme.colorScheme.outline
    val cursor = MaterialTheme.colorScheme.primary
    Canvas(
        modifier
            .fillMaxWidth()
            .height(96.dp)
            .semantics { contentDescription = "Evaluation graph, ${points.size} of $total plies reviewed" }
            .pointerInput(total) {
                detectTapGestures { o -> if (total > 0) currentOnSelect((o.x / size.width * total).roundToInt().coerceIn(0, total)) }
            },
    ) {
        drawRect(Color(0xFF2B2B33))
        if (total <= 0) return@Canvas
        fun x(ply: Int) = size.width * ply / total
        fun y(win: Double) = size.height * (1 - win / 100).toFloat()
        val area = Path().apply {
            moveTo(0f, size.height); lineTo(0f, y(50.0))
            points.forEach { lineTo(x(it.ply), y(it.whiteWin)) }
            lineTo(x(points.lastOrNull()?.ply ?: 0), size.height); close()
        }
        drawPath(area, Color(0xFFF2F0EA))
        drawLine(outline, Offset(0f, size.height / 2), Offset(size.width, size.height / 2), strokeWidth = 1.5f)
        drawLine(cursor, Offset(x(selectedPly), 0f), Offset(x(selectedPly), size.height), strokeWidth = 3f)
        points.filter { it.classification?.isError == true }.forEach {
            drawCircle(Color.White, 6.5f, Offset(x(it.ply), y(it.whiteWin)))
            drawCircle(classificationColor(it.classification!!), 5f, Offset(x(it.ply), y(it.whiteWin)))
        }
    }
}

@Preview(widthDp = 320)
@Composable
private fun EvalGraphPreview() {
    LunaTheme {
        EvalGraph(
            points = (1..20).map { GraphPoint(it, 50.0 + 30 * kotlin.math.sin(it / 3.0), if (it == 9) Classification.BLUNDER else null) },
            total = 24, selectedPly = 9, onSelect = {},
        )
    }
}
