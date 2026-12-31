package app.luna.chess.ui.welcome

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
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import app.luna.chess.core.model.PieceType
import app.luna.chess.ui.board.drawPiece
import app.luna.chess.ui.loading.sparkle
import app.luna.chess.ui.loading.springy
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/*
 * The pictures of the welcome cards: white first, then purple and blue. Like the loading screen, everything is a function
 * of the time in milliseconds, so any moment can be drawn on its own.
 */

internal val Ink = Color(0xFF24135F)
internal val Violet = Color(0xFF6A3DF5)
internal val Blue = Color(0xFF3F6BFF)
internal val Lilac = Color(0xFFB5A3FF)
internal val Mist = Color(0xFFF1EEFF)
private val Night = Color(0xFF1A0B45)
private val Pink = Color(0xFFF58CE8)
private val Dark = Color(0xFF3A2B80)

/** The moment the pictures start at, and stand still at when animations are off: each of them shows its point then. */
internal const val FIRST_MOMENT = 3_000f

private fun part(t: Float, from: Float, to: Float) = ((t - from) / (to - from)).coerceIn(0f, 1f)
private fun smooth(x: Float) = x * x * (3 - 2 * x)
private fun wave(t: Float, period: Float, shift: Float = 0f) = sin(2 * PI.toFloat() * (t / period + shift))
private fun lerp(a: Offset, b: Offset, x: Float) = Offset(lerp(a.x, b.x, x), lerp(a.y, b.y, x))
private fun path(d: String) = PathParser().parsePathString(d).toPath()

// ---- The knight that talks ----

enum class Mood { CALM, HAPPY, PUZZLED }

/** The board's knight, with its lower jaw as a part of its own, on the 100-unit grid of ui/board/PieceArt.kt. */
private val Body by lazy { path("M33 73c0-13 13-17 15-27-6 5-12 5-16 9-3 3-8 2-10-2l-2-4c-1-2 0-4 1-6l13-18 3-11c1-2 3-3 5-1l6 6c20 2 31 17 29 37l-2 17z") }
private val Base by lazy { path("M24 78c0-3 2-5 5-5h42c3 0 5 2 5 5v7c0 3-2 4-4 4H28c-2 0-4-1-4-4z") }
private val Back by lazy { path("M41 11l7 8c20 2 31 17 29 37l-2 19") }
private val Jaw by lazy { path("M20 48.5L37 46.5L40 50.5c-3 1-5.500 2-8 4.500c-3 3-8 2-10-2z") }
private val JawLine by lazy { path("M37 46.5L20 48.5l2 4.500c2 4 7 5 10 2c2.500-2.500 5-3.500 8-4.500") }
private val Strands by lazy { path("M55 22c8 6 12 14 12 24M49 31c7 5 10 13 9 22") }
private val Smile by lazy { path("M37.500 33c1.500-5 6.500-5 8 0") }
private val Sweat by lazy { path("M22 13c5 6 5 11 0 11s-5-5 0-11z") }

/** [mouth] and [blink] go from 0 to 1. The knight stands on the bottom of the canvas and looks to the right. */
internal fun DrawScope.talkingKnight(t: Float, mouth: Float, blink: Float, hop: Float, mood: Mood) {
    val unit = size.minDimension / 100
    val leap = 4 * hop * (1 - hop)
    val breath = 0.012f * wave(t, 2_600f)
    val squash = breath - 0.06f * leap
    val lean = 1.6f * wave(t, 3_900f) - 2.5f * mouth - 7 * leap + if (mood == Mood.PUZZLED) 8f else 0f
    val ground = Offset(size.width / 2, size.height - 6 * unit)
    drawOval(Violet.copy(alpha = 0.20f * (1 - 0.5f * leap)), ground - Offset(30 * unit * (1 - 0.25f * leap), 4 * unit), Size(60 * unit * (1 - 0.25f * leap), 8 * unit))
    val line = Stroke(3.6f, join = StrokeJoin.Round, cap = StrokeCap.Round)
    withTransform({
        translate(ground.x, ground.y - leap * 16 * unit)
        rotate(lean, Offset.Zero)
        scale(-unit * (1 + squash) * 1.02f, unit * (1 - squash) * 1.02f, Offset.Zero)
        translate(-50f, -89f)
    }) {
        drawPath(Body, Brush.linearGradient(listOf(Color.White, Color(0xFFE4DCFF)), Offset(30f, 20f), Offset(74f, 74f)))
        clipPath(Body) {
            drawPath(Back, Brush.linearGradient(listOf(Violet, Blue), Offset(48f, 14f), Offset(76f, 74f)), style = Stroke(21f))
            drawPath(Strands, Lilac.copy(alpha = 0.75f), style = Stroke(2.6f, cap = StrokeCap.Round))
        }
        drawPath(Body, Ink, style = line)
        // The mouth: the jaw turns down around the cheek, and what opens is dark.
        val drop = -24 * mouth
        if (mouth > 0.02f) {
            drawPath(Path().apply { moveTo(20.5f, 48f); lineTo(38f, 46f); lineTo(23f + 2 * mouth, 48f + 9 * mouth); close() }, Ink)
            drawPath(Path().apply { moveTo(26f, 49f + 3 * mouth); lineTo(36f, 47f); lineTo(27f, 49.5f + 5 * mouth); close() }, Pink)
        }
        rotate(drop, Offset(39f, 46.5f)) { drawPath(Jaw, Color(0xFFFBFAFF)); drawPath(JawLine, Ink, style = Stroke(3f, join = StrokeJoin.Round, cap = StrokeCap.Round)) }
        drawCircle(Ink, 1.3f, Offset(25.5f, 43.5f))
        drawOval(Pink.copy(alpha = 0.55f), Offset(36f, 38.5f), Size(8f, 4.6f))
        if (mood == Mood.HAPPY) drawPath(Smile, Ink, style = Stroke(3f, cap = StrokeCap.Round))
        else {
            val open = 1 - 0.9f * blink
            drawOval(Ink, Offset(41.5f - 3.7f, 31f - 4.9f * open), Size(7.4f, 9.8f * open))
            if (blink < 0.5f) drawCircle(Color.White, 1.5f, Offset(40.2f, 29f))
        }
        if (mood == Mood.PUZZLED) { drawPath(Sweat, Color(0xFF7FA6FF)); drawPath(Sweat, Ink, style = Stroke(2f, join = StrokeJoin.Round)) }
        drawPath(Base, Brush.horizontalGradient(listOf(Blue, Violet), 24f, 76f))
        drawPath(Base, Ink, style = line)
        drawPath(sparkle(Offset(50f, 81f), 5f), Color.White)
    }
}

// ---- Behind everything ----

private class Floating(val type: PieceType, val x: Float, val y: Float, val dp: Float, val depth: Float, val tilt: Float)

private val FLOATING = listOf(
    Floating(PieceType.QUEEN, 0.90f, 0.20f, 74f, 0.5f, 14f), Floating(PieceType.ROOK, 0.02f, 0.34f, 58f, 0.35f, -16f),
    Floating(PieceType.PAWN, 0.97f, 0.55f, 50f, 0.8f, 20f), Floating(PieceType.BISHOP, 0.05f, 0.76f, 78f, 0.7f, -12f),
    Floating(PieceType.KING, 0.95f, 0.84f, 84f, 0.45f, 10f), Floating(PieceType.PAWN, 0.62f, 0.035f, 40f, 0.3f, -18f),
)

/** White, a lilac glow behind the knight, a chessboard running away at the bottom, and pieces that drift. [scroll] is the page. */
internal fun DrawScope.whiteHall(t: Float, scroll: Float) {
    drawRect(Color.White)
    val glow = size.width * 0.75f
    val from = Offset(size.width * (0.2f + 0.12f * scroll), size.height * 0.10f)
    drawCircle(Brush.radialGradient(listOf(Lilac.copy(alpha = 0.34f), Color.Transparent), from, glow), glow, from)
    val low = Offset(size.width * (0.95f - 0.12f * scroll), size.height * 0.92f)
    drawCircle(Brush.radialGradient(listOf(Blue.copy(alpha = 0.18f), Color.Transparent), low, glow), glow, low)

    // The floor: rows get lower towards the horizon.
    val horizon = size.height * 0.76f
    val eye = Offset(size.width * (0.5f - 0.06f * (scroll - 2)), horizon - size.height * 0.05f)
    val rows = 7
    fun y(row: Int) = lerp(horizon, size.height, (row.toFloat() / rows).let { it * it })
    fun x(column: Int, y: Float) = eye.x + (column * size.width * 0.23f) * (y - eye.y) / (size.height - eye.y)
    for (row in 0 until rows) for (column in -9..8) if ((row + column) % 2 != 0) {
        val (top, bottom) = y(row) to y(row + 1)
        drawPath(Path().apply { moveTo(x(column, top), top); lineTo(x(column + 1, top), top); lineTo(x(column + 1, bottom), bottom); lineTo(x(column, bottom), bottom); close() }, Violet, alpha = 0.13f * (row + 1) / rows)
    }

    FLOATING.forEachIndexed { i, p ->
        val side = p.dp.dp.toPx()
        val at = Offset(size.width * p.x - side / 2 - (scroll - 1) * p.depth * 34.dp.toPx(), size.height * p.y + 7.dp.toPx() * wave(t, 5_200f, i * 0.23f))
        rotate(p.tilt + 5 * wave(t, 7_400f, i * 0.31f), at + Offset(side / 2, side / 2)) { drawPiece(p.type, at, side, Color.White, lerp(Color.White, Lilac, 0.35f + 0.5f * p.depth)) }
    }
}

// ---- The pictures on the cards. [enter] goes from 0 to 1 when the card comes to the middle. ----

private fun DrawScope.sky(from: Color, to: Color) = drawRect(Brush.linearGradient(listOf(from, to), Offset.Zero, Offset(size.width, size.height)))

private val STARS = listOf(0.08f to 0.20f, 0.22f to 0.10f, 0.36f to 0.27f, 0.66f to 0.13f, 0.80f to 0.30f, 0.93f to 0.12f, 0.12f to 0.52f, 0.90f to 0.55f)
private fun DrawScope.stars(t: Float, color: Color = Color.White) = STARS.forEachIndexed { i, (x, y) ->
    val shine = 0.5f + 0.5f * wave(t, 2_300f + 310 * i, i * 0.17f)
    drawPath(sparkle(Offset(size.width * x, size.height * y), (3.5f + 3.5f * shine) * density), if (i % 3 == 1) Pink else color, alpha = 0.35f + 0.6f * shine)
}

private fun DrawScope.moon(at: Offset, r: Float) {
    drawCircle(Brush.radialGradient(listOf(Color.White.copy(alpha = 0.35f), Color.Transparent), at, r * 2), r * 2, at)
    drawCircle(Brush.linearGradient(listOf(Color.White, Color(0xFFCFC2FF)), at - Offset(r, r), at + Offset(r, r)), r, at)
}

/** All six pieces in front of the moon; they jump up one after the other. */
internal fun DrawScope.crewPicture(t: Float, enter: Float) {
    sky(Violet, Blue)
    stars(t)
    moon(Offset(size.width / 2, size.height * 0.46f), size.height * 0.34f)
    val floor = size.height * 0.80f
    for (i in -5..5) drawPath(
        Path().apply {
            val w = size.width / 7
            moveTo(size.width / 2 + i * w, floor); lineTo(size.width / 2 + (i + 1) * w, floor)
            lineTo(size.width / 2 + (i + 1) * w * 1.5f, size.height); lineTo(size.width / 2 + i * w * 1.5f, size.height); close()
        },
        if (i % 2 == 0) Color.White else Dark, alpha = if (i % 2 == 0) 0.30f else 0.35f,
    )
    val crew = listOf(PieceType.ROOK to 0.80f, PieceType.BISHOP to 0.9f, PieceType.QUEEN to 1.08f, PieceType.KING to 1.14f, PieceType.KNIGHT to 0.94f, PieceType.PAWN to 0.74f)
    val room = size.width / 6.6f
    crew.forEachIndexed { i, (type, scale) ->
        val pop = springy(part(enter, 0.08f * abs(i - 2.5f), 0.08f * abs(i - 2.5f) + 0.6f)).coerceAtLeast(0f)
        // A wave goes through the row.
        val jump = (wave(t, 2_800f, -i * 0.09f) - 0.72f).coerceAtLeast(0f) * 42 * density
        val side = minOf(size.height * 0.52f, room * 1.5f) * scale
        val at = Offset(size.width / 2 + (i - 2.5f) * room, floor + size.height * 0.10f - jump + (1 - pop) * size.height * 0.6f)
        drawOval(Night.copy(alpha = 0.30f), Offset(at.x - side * 0.27f, floor + size.height * 0.07f), Size(side * 0.54f, side * 0.10f))
        drawPiece(type, Offset(at.x - side / 2, at.y - side * 0.89f), side, Color.White, Ink)
    }
}

/** Behind the phone of the demos. */
internal fun DrawScope.demoSky(t: Float) { sky(Violet, Blue); stars(t) }

/** Pieces look over the edge of the card; they jump for joy when a name was found. */
internal fun DrawScope.peekingPicture(t: Float, enter: Float, joy: Boolean) {
    sky(Violet, Blue)
    stars(t)
    val row = listOf(PieceType.ROOK, PieceType.KNIGHT, PieceType.BISHOP, PieceType.QUEEN, PieceType.KING, PieceType.PAWN)
    val room = size.width / row.size
    val side = minOf(size.height * 1.05f, room * 1.35f)
    row.forEachIndexed { i, type ->
        val up = springy(part(enter, 0.07f * i, 0.07f * i + 0.55f)).coerceAtLeast(0f)
        val bob = if (joy) abs(wave(t, 900f, i * 0.13f)) * 0.22f else 0.05f * wave(t, 2_400f, i * 0.21f)
        drawPiece(type, Offset(room * (i + 0.5f) - side / 2, size.height - side * (0.80f * up + bob)), side, Color.White, Ink)
    }
}

/** Night: the pieces sleep under the moon, and the knight keeps watch. */
internal fun DrawScope.nightPicture(t: Float, enter: Float, text: TextMeasurer) {
    sky(Night, Color(0xFF5237D6))
    stars(t)
    val r = size.height * 0.20f
    val at = Offset(size.width * 0.78f, size.height * (0.30f + 0.4f * (1 - smooth(enter))))
    val bite = Path().apply { addOval(Rect(at + Offset(-r * 0.55f, -r * 0.25f), r * 0.92f)) }
    drawCircle(Brush.radialGradient(listOf(Lilac.copy(alpha = 0.45f), Color.Transparent), at, r * 2.4f), r * 2.4f, at)
    clipPath(bite, ClipOp.Difference) { drawCircle(Brush.linearGradient(listOf(Color.White, Color(0xFFCFC2FF)), at - Offset(r, r), at + Offset(r, r)), r, at) }
    val floor = size.height * 0.86f
    drawOval(Violet, Offset(-size.width * 0.2f, floor - size.height * 0.10f), Size(size.width * 1.4f, size.height * 0.6f))
    val side = minOf(size.height * 0.46f, size.width * 0.25f)
    listOf(Triple(PieceType.PAWN, 0.14f, -13f), Triple(PieceType.ROOK, 0.36f, 9f), Triple(PieceType.PAWN, 0.56f, 14f)).forEachIndexed { i, (type, x, tilt) ->
        val foot = Offset(size.width * x, floor + size.height * 0.02f)
        val breath = 1 + 0.03f * wave(t, 3_200f, i * 0.2f)
        withTransform({ rotate(tilt, foot); scale(1f, breath, foot) }) { drawPiece(type, foot - Offset(side / 2, side * 0.89f), side, Color(0xFFD9D0FF), Ink) }
        for (k in 0..1) {
            val x01 = ((t + i * 700 + k * 1_300) % 2_600f) / 2_600f
            val z = text.measure("z", TextStyle(color = Color.White, fontSize = (side * (0.13f + 0.12f * x01)).toSp(), fontWeight = FontWeight.Bold))
            drawText(z, topLeft = foot + Offset(side * (0.16f + 0.18f * x01), -side * (0.95f + 0.55f * x01)), alpha = sin(PI.toFloat() * x01) * 0.9f)
        }
    }
    // The watch walks up and down.
    val walk = wave(t, 6_400f)
    val step = abs(wave(t, 800f)) * side * 0.07f
    val foot = Offset(size.width * (0.81f + 0.055f * walk), floor + size.height * 0.03f - step)
    val left = wave(t, 6_400f, 0.25f) < 0
    withTransform({ scale(if (left) 1f else -1f, 1f, foot) }) { drawPiece(PieceType.KNIGHT, foot - Offset(side * 0.6f, side * 1.07f), side * 1.2f, Color.White, Ink) }
}

/** The pages as squares of a board: a pawn walks along them and becomes a queen on the last. */
internal fun DrawScope.pawnsWay(pages: Int, at: Float) {
    val cell = size.width / pages
    val square = Size(cell, cell)
    val top = size.height - cell
    for (i in 0 until pages) {
        val near = (1 - abs(at - i)).coerceIn(0f, 1f)
        val shape = CornerRadius(cell * 0.24f)
        val inset = cell * 0.06f
        val from = Offset(i * cell + inset, top + inset)
        val inner = Size(square.width - 2 * inset, square.height - 2 * inset)
        drawRoundRect(lerp(if (i % 2 == 0) Color(0xFFE6E0FF) else Color(0xFFCABFFF), Violet, near), from, inner, shape)
    }
    val hop = abs(sin(PI.toFloat() * (at - at.toInt()))) * cell * 0.4f
    val crowned = smooth(part(at, pages - 1.6f, pages - 1.1f))
    val side = cell * (1.1f + 0.2f * crowned)
    val corner = Offset(at * cell + (cell - side) / 2, size.height - cell * 0.12f - side * 0.89f - hop)
    drawPiece(if (crowned > 0.5f) PieceType.QUEEN else PieceType.PAWN, corner, side, Color.White, Ink)
}
