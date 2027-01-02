package app.luna.chess.ui.loading

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.sin

/*
 * The start-up animation. On a 3×3 board a knight can go round all eight outer squares with its own moves and never
 * reaches the middle one. So the moon of the logo takes the middle, and the knight jumps out of it and circles it.
 * Everything is a function of the time since the start in milliseconds, so any moment can be drawn on its own.
 */

/** The knight has left the logo and stands on its first square. */
internal const val FIRST_LANDING = 620f
/** One move of the knight: the jump, then a rest. */
internal const val MOVE = 560f
private const val JUMP = 420f
private const val LIFT_OFF = 120f

/** (column, row) in the order the knight visits them; each step, and the one back to the start, is a knight's move. */
internal val CIRCUIT = listOf(0 to 2, 2 to 1, 0 to 0, 1 to 2, 2 to 0, 0 to 1, 2 to 2, 1 to 0)

private val Night = Color(0xFF1A0B45)
private val Ink = Color(0xFF1E0A5E)
private val Lilac = Color(0xFFB5A3FF)
private val Pink = Color(0xFFF58CE8)
private val MoonLight = Color.White
private val MoonShade = Color(0xFFCFC2FF)

private fun path(d: String) = PathParser().parsePathString(d).toPath()
/** The board's knight (ui/board/PieceArt.kt), and the bust of it that res/drawable/luna_logo.xml cuts out of the moon. */
private val Body by lazy { path("M33 73c0-13 13-17 15-27-6 5-12 5-16 9-3 3-8 2-10-2l-2-4c-1-2 0-4 1-6l13-18 3-11c1-2 3-3 5-1l6 6c20 2 31 17 29 37l-2 17z") }
private val Mane by lazy { path("M60 31c7 7 9 16 8 28") }
private val Base by lazy { path("M24 78c0-3 2-5 5-5h42c3 0 5 2 5 5v7c0 3-2 4-4 4H28c-2 0-4-1-4-4z") }
private val Bust by lazy { path("M31.49 88.73C35.36 74.95 45.58 67.9 48 55C42 60 34 60 29 65C25 69 19 67 17 62L15 57C14 54 15 51 17 48L31 28L34 15C35 11 39 10 42 13L50 21C69.69 23.27 82.49 35.86 86.68 53.56A47.17 47.17 0 0 1 31.49 88.73Z") }

private fun part(t: Float, from: Float, to: Float) = ((t - from) / (to - from)).coerceIn(0f, 1f)
private fun smooth(x: Float) = x * x * (3 - 2 * x)
/** Shoots a little past the end and comes back. */
internal fun springy(x: Float): Float { val y = x - 1; return 1 + 2.7f * y * y * y + 1.7f * y * y }

/** Draws moment [t] of the animation around the middle of the canvas. */
internal fun DrawScope.knightsCircuit(t: Float) {
    val unit = 1.dp.toPx()
    val cell = 64 * unit
    fun middle(square: Pair<Int, Int>) = center + Offset((square.first - 1) * cell, (square.second - 1) * cell)

    // The squares pop up around the moon; the ones the knight has just left keep glowing for a moment.
    for (row in 0..2) for (column in 0..2) {
        val square = column to row
        if (square == 1 to 1) continue
        val order = CIRCUIT.indexOf(square)
        val pop = springy(part(t, 220f + order * 35, 520f + order * 35))
        if (pop <= 0f) continue
        val sinceLanding = t - FIRST_LANDING - order * MOVE
        val glow = if (sinceLanding < 0) 0f else exp(-(sinceLanding % (MOVE * CIRCUIT.size)) / 1_100f)
        val side = cell * 0.92f * pop
        val rest = if ((column + row) % 2 == 0) 0.10f else 0.19f
        drawRoundRect(lerp(Lilac.copy(alpha = rest), Lilac.copy(alpha = 0.62f), glow), middle(square) - Offset(side / 2, side / 2), Size(side, side), CornerRadius(11 * unit * pop))
    }

    // The moon: as in the logo at first, then the middle square's.
    val logo = 149 * unit / 57
    val crouch = 1 - 0.05f * smooth(part(t, 0f, LIFT_OFF))
    val shrink = part(t, 170f, 620f).let { lerp(smooth(it), springy(it), it) }
    val moon = lerp(28 * logo * crouch, 23 * unit * (1 + 0.03f * sin(t / 420)), shrink)
    val halo = moon * 2.1f
    drawCircle(Brush.radialGradient(listOf(Lilac.copy(alpha = 0.38f * part(t, 400f, 900f)), Color.Transparent), center, halo), halo)
    drawCircle(Brush.linearGradient(listOf(MoonLight, MoonShade), center - Offset(moon, moon), center + Offset(moon, moon)), moon)

    // The knight on the moon, which fades while the white one takes its place.
    val grid = logo * 0.6f * crouch
    val origin = center + Offset(-24.5f * logo * crouch, -25.5f * logo * crouch)
    val bust = 1 - part(t, LIFT_OFF + 10, LIFT_OFF + 45)
    if (bust > 0) withTransform({ translate(origin.x, origin.y); scale(grid, grid, Offset.Zero) }) {
        drawPath(Bust, Ink, alpha = bust)
        drawPath(sparkle(Offset(44f, 37f), 8.6f), Pink)
    }
    if (t < LIFT_OFF) return

    // Which jump it is, how far along (0 to 1), and how long since it landed.
    val first = t < FIRST_LANDING
    val clock = t - FIRST_LANDING
    val move = if (first) 0 else (clock / MOVE).toInt()
    val inMove = if (first) 0f else clock - move * MOVE
    val rest = MOVE - JUMP
    val p = if (first) part(t, LIFT_OFF, FIRST_LANDING) else part(inMove, rest, MOVE)
    val from = CIRCUIT[move % CIRCUIT.size]
    val to = if (first) from else CIRCUIT[(move + 1) % CIRCUIT.size]
    fun stand(square: Pair<Int, Int>) = middle(square) + Offset(0f, cell * 0.36f)
    fun faces(step: Int): Float { // 1 left, as it is drawn; -1 right
        val n = CIRCUIT.size
        return if (step < 0 || CIRCUIT[(step + 1) % n].first < CIRCUIT[step % n].first) 1f else -1f
    }

    val leap = sin(PI.toFloat() * p)
    val ground = if (first) lerp(origin + Offset(50f, 89f) * grid, stand(from), smooth(p)) else lerp(stand(from), stand(to), p)
    val height = 4 * p * (1 - p) * (if (first) 46 else 32) * unit
    val scale = if (first) lerp(grid, 0.6f * unit, smooth(p)) else 0.6f * unit * (1 + 0.14f * leap)
    // It turns round as it takes off; narrower for a moment, but never so thin that it vanishes.
    val turn = if (first) 1f else lerp(faces(move - 1), faces(move), smooth(part(p, 0f, 0.3f)))
    val mirror = if (turn < 0) turn.coerceAtMost(-0.55f) else turn.coerceAtLeast(0.55f)
    val landed = if (first || p > 0) 0f else 0.2f * exp(-inMove / 55) * cos(inMove / 38)
    val ready = if (first || p > 0) 0f else 0.10f * smooth(part(inMove, rest - 70, rest))
    val squash = landed + ready - 0.07f * leap
    val lean = 13 * sin(2 * PI.toFloat() * p) * mirror * (if (first) smooth(part(p, 0.08f, 0.35f)) else 1f)

    // What the landing leaves behind: a ring round the square and three sparkles.
    if (!first && inMove < 380f) {
        val x = inMove / 380f
        val side = cell * lerp(0.92f, 1.42f, 1 - (1 - x) * (1 - x))
        drawRoundRect(Lilac, middle(from) - Offset(side / 2, side / 2), Size(side, side), CornerRadius(15 * unit), Stroke(2.2f * unit * (1 - x)), alpha = 0.8f * (1 - x))
        for (i in -1..1) {
            val angle = -PI.toFloat() / 2 + i * 1.05f
            val far = (22 + 24 * (1 - (1 - x) * (1 - x))) * unit
            drawPath(sparkle(middle(from) + Offset(cos(angle) * far, sin(angle) * far + 10 * unit * x * x), (if (i == 0) 5f else 6.5f) * unit * (1 - x)), Pink)
        }
    }

    val lift = height / (46 * unit)
    val shade = Size(44 * scale * (1 - 0.35f * lift), 9 * scale)
    if (!first || p > 0.5f) drawOval(Night.copy(alpha = 0.55f * (1 - 0.6f * lift)), ground - Offset(shade.width / 2, shade.height * 0.6f), shade)

    val fur = if (first) lerp(lerp(Ink, Lilac, part(p, 0f, 0.12f)), Color.White, part(p, 0.1f, 0.3f)) else Color.White
    val line = Stroke(4f, join = StrokeJoin.Round, cap = StrokeCap.Round)
    withTransform({
        translate(ground.x, ground.y - height)
        rotate(lean, Offset(0f, -40 * scale))
        scale(scale * mirror * (1 + 0.7f * squash), scale * (1 - squash), Offset.Zero)
        translate(-50f, -89f)
    }) {
        val appear = if (first) part(t, LIFT_OFF, LIFT_OFF + 30) else 1f
        listOf(Body, Base).forEach { drawPath(it, fur, alpha = appear); drawPath(it, Ink, alpha = appear, style = line) }
        drawPath(Mane, Ink, alpha = if (first) part(p, 0.2f, 0.5f) else 1f, style = line)
        drawPath(sparkle(Offset(44f, 37f), 8.6f), Pink)
    }
}

/**
 * The end: the moon opens, and the app is behind it. [open] goes from 0 to 1; [screen] draws the start-up screen,
 * of which only the part outside the moon is left.
 */
internal fun DrawScope.moonOpens(open: Float, screen: DrawScope.() -> Unit) {
    if (open <= 0f) return screen()
    val unit = 1.dp.toPx()
    val whole = hypot(size.width, size.height) / 2 + 40 * unit
    val hole = whole * open * open * open
    // As wide as the moon at first, so the hole starts in its middle.
    val band = 23 * unit * (1 - open * open) + 3 * unit
    clipPath(Path().apply { addOval(Rect(center, hole)) }, ClipOp.Difference) { screen() }
    val outer = hole + band
    drawCircle(Brush.linearGradient(listOf(MoonLight, MoonShade), center - Offset(outer, outer), center + Offset(outer, outer)), hole + band / 2, style = Stroke(band + unit))
}

private fun lerp(a: Offset, b: Offset, x: Float) = Offset(lerp(a.x, b.x, x), lerp(a.y, b.y, x))

internal fun sparkle(at: Offset, r: Float) = Path().apply {
    val q = r * 0.16f
    moveTo(at.x, at.y - r)
    quadraticTo(at.x + q, at.y - q, at.x + r, at.y)
    quadraticTo(at.x + q, at.y + q, at.x, at.y + r)
    quadraticTo(at.x - q, at.y + q, at.x - r, at.y)
    quadraticTo(at.x - q, at.y - q, at.x, at.y - r)
    close()
}
