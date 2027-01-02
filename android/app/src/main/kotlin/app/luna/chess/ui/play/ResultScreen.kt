package app.luna.chess.ui.play

import android.animation.ValueAnimator
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import app.luna.chess.core.Review
import app.luna.chess.core.ReviewStatus
import app.luna.chess.core.model.Piece
import app.luna.chess.core.model.PieceType
import app.luna.chess.core.model.Side
import app.luna.chess.di.FakeAppContainer
import app.luna.chess.ui.board.drawPiece
import app.luna.chess.ui.common.Button
import app.luna.chess.ui.common.ErrorText
import app.luna.chess.ui.common.Muted
import app.luna.chess.ui.common.OutlinedButton
import app.luna.chess.ui.common.TextButton
import app.luna.chess.ui.daily.DailyText
import app.luna.chess.ui.loading.sparkle
import app.luna.chess.ui.loading.springy
import app.luna.chess.ui.theme.LunaTheme
import app.luna.chess.ui.welcome.Blue
import app.luna.chess.ui.welcome.Lilac
import app.luna.chess.ui.welcome.Violet
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.sin

/** The animation runs once, in milliseconds; then the picture stands still. */
private const val END = 4_200f
/** What players see who turned animations off: everything has landed and the confetti is in the air. */
private const val STILL = 1_500f

/** How a game in Play ended. Stockfish reviews it meanwhile, and goes on when the player starts the next one. */
@Composable
fun ResultScreen(s: PlayState, onReview: () -> Unit, onNewGame: () -> Unit, onBoard: () -> Unit, onLuna: () -> Unit) {
    val outcome = s.outcome ?: return // fading out behind the next game
    BackHandler(enabled = s.resultOpen, onBack = onBoard)
    val moving = remember { ValueAnimator.areAnimatorsEnabled() }
    var played by rememberSaveable { mutableStateOf(false) }
    val time = remember { Animatable(if (!moving) STILL else if (played) END else 0f) }
    LaunchedEffect(Unit) {
        if (moving && !played) { played = true; time.animateTo(END, tween(END.toInt(), easing = LinearEasing)) }
    }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.fillMaxHeight().widthIn(max = 480.dp).padding(horizontal = 24.dp, vertical = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            // The buttons stay in sight on a small phone; what is above them scrolls.
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().padding(bottom = 10.dp)) {
                val picture = (maxHeight - 240.dp).coerceIn(110.dp, 280.dp)
                Column(
                    Modifier.verticalScroll(rememberScrollState()).heightIn(min = maxHeight),
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
                ) {
                    Canvas(Modifier.fillMaxWidth().height(picture)) { kings(outcome, s.userSide, time.value) }
                    Column(Modifier.semantics(mergeDescendants = true) { heading(); liveRegion = LiveRegionMode.Polite }, horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            when (outcome) { Outcome.WON -> "You won!"; Outcome.LOST -> "You lost"; Outcome.DRAWN -> "It’s a draw" },
                            style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.Bold,
                        )
                        Text(
                            listOfNotNull(s.resultReason, DailyText.count((s.tree.mainline.size + 1) / 2, "move").takeIf { s.tree.mainline.isNotEmpty() }).joinToString(" · "),
                            style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
                        )
                    }
                    Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainer) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { ReviewNews(s) }
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(onClick = onReview, enabled = s.youMoved && !s.reviewing, modifier = Modifier.weight(1f).heightIn(min = 52.dp)) { Text(if (s.reviewing) "Opening…" else "Review") }
                Button(onClick = onNewGame, modifier = Modifier.weight(1f).heightIn(min = 52.dp)) { Text("New game") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                TextButton(onClick = onBoard) { Text("See the board") }
                TextButton(onClick = onLuna) { Text("Ask Luna") }
            }
        }
        if (outcome == Outcome.WON) Canvas(Modifier.matchParentSize()) { confetti(time.value) }
    }
}

@Composable
private fun ReviewNews(s: PlayState) {
    val review = s.review
    s.error?.let { ErrorText(it) }
    when {
        !s.youMoved -> Muted("You made no move, so there is nothing to review.")
        review?.status == ReviewStatus.DONE -> {
            Text("Stockfish has reviewed your game", fontWeight = FontWeight.SemiBold)
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Accuracy("Your accuracy", review, s.userSide, Modifier.weight(1f))
                Accuracy(s.strength.opponent, review, s.userSide.opposite, Modifier.weight(1f))
            }
            val look = review.plies.count { it.side == s.userSide && it.isCritical }
            Muted(if (look == 0) "No mistakes found in your moves." else "${DailyText.count(look, "move")} of yours worth another look.")
        }
        review == null || review.running -> {
            Text("Stockfish is reviewing your game", fontWeight = FontWeight.SemiBold)
            LinearProgressIndicator(progress = { if (review == null || review.total == 0) 0f else review.done.toFloat() / review.total }, modifier = Modifier.fillMaxWidth())
            Muted("It goes on while you play the next one. You’ll find it under Games → Local games.")
        }
        else -> Muted("The review stopped. Tap Review to go on with it.")
    }
}

@Composable
private fun Accuracy(name: String, review: Review, side: Side, modifier: Modifier) = Column(modifier) {
    Text((if (side == Side.WHITE) review.accuracyWhite else review.accuracyBlack)?.let { "%.1f%%".format(it) } ?: "—", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
    Text(name, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

// ---- The pictures: functions of the time, like those of the welcome cards. ----

private val Gold = Color(0xFFFFC53D)
private val CONFETTI = listOf(Gold, Violet, Blue, Lilac, Color(0xFFF58CE8), Color(0xFF4FD8CF))

private fun part(t: Float, from: Float, to: Float) = ((t - from) / (to - from)).coerceIn(0f, 1f)
private fun wave(x: Float) = sin(2 * PI.toFloat() * x)
/** A number from 0 to 1 that is always the same for [i] and [salt]. */
private fun chance(i: Int, salt: Int): Float = (sin(i * 12.9898f + salt * 78.233f) * 43_758.547f).let { it - floor(it) }

/** Your king in front of the moon: he jumps for joy, falls over, or shakes hands. */
private fun DrawScope.kings(outcome: Outcome, side: Side, t: Float) {
    val r = size.height * 0.42f
    val moon = Offset(size.width / 2, size.height * 0.46f)
    val floor = size.height * 0.93f
    val rise = springy(part(t, 0f, 520f)).coerceAtLeast(0f)
    val sky = when (outcome) {
        Outcome.WON -> listOf(Violet, Blue)
        Outcome.LOST -> listOf(Color(0xFF6F668F), Color(0xFF9D95BD))
        Outcome.DRAWN -> listOf(Color(0xFF8C7BEA), Color(0xFF7FA0FF))
    }
    val glow = if (outcome == Outcome.WON) Gold else Lilac
    drawCircle(Brush.radialGradient(listOf(glow.copy(alpha = 0.45f), Color.Transparent), moon, r * 1.7f), r * 1.7f, moon)
    val rays = Brush.radialGradient(0.6f to Gold.copy(alpha = 0.40f), 1f to Color.Transparent, center = moon, radius = r * 1.5f)
    if (outcome == Outcome.WON) for (i in 0 until 12) rotate(i * 30f + t * 0.006f, moon) {
        drawPath(Path().apply { moveTo(moon.x, moon.y); lineTo(moon.x - r * 0.16f, moon.y - r * 1.5f * rise); lineTo(moon.x + r * 0.16f, moon.y - r * 1.5f * rise); close() }, rays)
    }
    drawCircle(Brush.linearGradient(sky, moon - Offset(r, r), moon + Offset(r, r)), r * rise, moon)
    if (outcome != Outcome.LOST) for (i in 0 until 7) {
        val shine = part(t, 250f + 110 * i, 700f + 110 * i) * (0.75f + 0.25f * wave(t / 1_400f + i * 0.3f))
        drawPath(sparkle(moon + Offset(r * (chance(i, 3) * 1.5f - 0.75f), r * (chance(i, 4) - 0.85f)), r * 0.09f * shine), Color.White, alpha = 0.9f * shine)
    }

    fun king(of: Side, x: Float, height: Float, from: Float, hop: Float = 0f, tilt: Float = 0f) {
        val up = springy(part(t, from, from + 520)).coerceAtLeast(0f)
        // The drawing stands on y = 89 of its 100 units; he falls over the edge of his foot at x = 76.
        val foot = Offset(x, floor)
        // His shadow goes with him when he falls.
        val middle = x + height * 0.66f * (tilt / 90).coerceAtLeast(0f).let { it * it }
        drawOval(Color.Black.copy(alpha = 0.22f * up), Offset(middle - height * 0.34f, floor - height * 0.05f), Size(height * 0.68f, height * 0.10f))
        withTransform({ translate(0f, -hop - height * 0.10f * (1 - up)); rotate(tilt, foot + Offset(height * 0.26f, 0f)); scale(up, up, foot) }) {
            drawPiece(Piece(of, PieceType.KING), foot - Offset(height / 2, height * 0.89f), height)
        }
    }
    val tall = size.height * 0.84f
    when (outcome) {
        Outcome.WON -> {
            val hops = part(t, 700f, 2_500f)
            king(side, moon.x, tall, 120f, hop = abs(sin(PI.toFloat() * 3 * hops)) * (1 - hops) * size.height * 0.16f)
        }
        Outcome.LOST -> {
            king(side.opposite, moon.x + r * 0.72f, tall * 0.86f, 120f)
            // He sways, falls and bounces once.
            val fall = part(t, 800f, 1_250f)
            val bounce = sin(PI.toFloat() * part(t, 1_250f, 1_480f)) * 7
            king(side, moon.x - r * 1.35f, tall * 0.74f, 0f, tilt = 84f * fall * fall - bounce)
        }
        Outcome.DRAWN -> {
            val lean = 7 * springy(part(t, 750f, 1_250f))
            king(Side.WHITE, moon.x - r * 0.52f, tall * 0.84f, 60f, tilt = lean)
            king(Side.BLACK, moon.x + r * 0.52f, tall * 0.84f, 200f, tilt = -lean)
        }
    }
}

private fun DrawScope.confetti(t: Float) {
    if (t >= END) return
    for (i in 0 until 90) {
        val x01 = part(t, 250f + 900 * chance(i, 1), 2_700f + 1_500 * chance(i, 2))
        if (x01 == 0f || x01 == 1f) continue
        val at = Offset(size.width * chance(i, 5) + 14.dp.toPx() * wave(t / 1_300f + chance(i, 6)), -20.dp.toPx() + (size.height + 20.dp.toPx()) * (0.35f * x01 + 0.65f * x01 * x01))
        val side = (6 + 5 * chance(i, 7)).dp.toPx()
        val turn = wave(t / (700f + 500 * chance(i, 8)) + chance(i, 9))
        rotate(360 * chance(i, 10) + t * (chance(i, 11) - 0.5f) * 0.5f, at) {
            // Seen from the edge, a piece of paper is thin.
            val thin = side * (0.2f + 0.8f * abs(turn))
            drawRoundRect(CONFETTI[i % CONFETTI.size], at - Offset(side / 2, thin / 2), Size(side, thin), CornerRadius(1.dp.toPx()), alpha = ((1 - x01) * 4).coerceAtMost(1f))
        }
    }
}

@Preview(showBackground = true, widthDp = 400, heightDp = 760)
@Composable
private fun ResultScreenPreview() {
    val vm = remember { PlayViewModel(FakeAppContainer()).apply { newGame(); resign() } }
    LunaTheme { Box { ResultScreen(vm.state.value, {}, {}, {}, {}) } }
}
