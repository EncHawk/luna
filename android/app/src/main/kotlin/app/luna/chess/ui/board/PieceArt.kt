package app.luna.chess.ui.board

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import app.luna.chess.core.model.Piece
import app.luna.chess.core.model.PieceType
import app.luna.chess.core.model.Side

/**
 * Luna's own piece set, drawn from simple geometric silhouettes in a unit square
 * (0..1, y down). No third-party piece art is used.
 */
fun DrawScope.drawPiece(piece: Piece, topLeft: Offset, size: Float) {
    val white = piece.side == Side.WHITE
    val fill = if (white) Color(0xFFF8F5EE) else Color(0xFF2A2B36)
    val line = if (white) Color(0xFF22232B) else Color(0xFF0B0C10)
    val detail = if (white) Color(0xFF22232B) else Color(0xFFE6E1D3)
    val stroke = Stroke(width = size * 0.035f, join = StrokeJoin.Round, cap = StrokeCap.Round)
    fun pt(x: Float, y: Float) = Offset(topLeft.x + x * size, topLeft.y + y * size)
    fun poly(vararg xy: Float) = Path().apply {
        moveTo(pt(xy[0], xy[1]).x, pt(xy[0], xy[1]).y)
        var i = 2
        while (i < xy.size) { val p = pt(xy[i], xy[i + 1]); lineTo(p.x, p.y); i += 2 }
        close()
    }
    fun shape(path: Path) { drawPath(path, fill); drawPath(path, line, style = stroke) }
    fun ball(cx: Float, cy: Float, r: Float) { drawCircle(fill, r * size, pt(cx, cy)); drawCircle(line, r * size, pt(cx, cy), style = stroke) }

    val base = Path().apply {
        addRoundRect(RoundRect(Rect(pt(0.24f, 0.78f), pt(0.76f, 0.88f)), CornerRadius(size * 0.03f)))
    }
    when (piece.type) {
        PieceType.PAWN -> {
            shape(poly(0.35f, 0.79f, 0.42f, 0.52f, 0.58f, 0.52f, 0.65f, 0.79f))
            ball(0.5f, 0.40f, 0.12f)
        }
        PieceType.ROOK -> shape(
            poly(
                0.31f, 0.79f, 0.34f, 0.42f, 0.28f, 0.42f, 0.28f, 0.20f, 0.37f, 0.20f, 0.37f, 0.28f,
                0.455f, 0.28f, 0.455f, 0.20f, 0.545f, 0.20f, 0.545f, 0.28f, 0.63f, 0.28f, 0.63f, 0.20f,
                0.72f, 0.20f, 0.72f, 0.42f, 0.66f, 0.42f, 0.69f, 0.79f,
            ),
        )
        PieceType.KNIGHT -> {
            shape(
                poly(
                    0.32f, 0.79f, 0.38f, 0.57f, 0.30f, 0.52f, 0.26f, 0.43f, 0.39f, 0.29f, 0.43f, 0.17f,
                    0.50f, 0.24f, 0.60f, 0.22f, 0.70f, 0.36f, 0.73f, 0.57f, 0.68f, 0.79f,
                ),
            )
            drawCircle(detail, size * 0.028f, pt(0.46f, 0.33f))
            drawLine(detail, pt(0.29f, 0.44f), pt(0.36f, 0.42f), strokeWidth = size * 0.025f, cap = StrokeCap.Round)
        }
        PieceType.BISHOP -> {
            val body = Path().apply {
                val a = pt(0.36f, 0.79f); moveTo(a.x, a.y)
                val c1 = pt(0.27f, 0.55f); val c2 = pt(0.40f, 0.30f); val top = pt(0.5f, 0.23f)
                cubicTo(c1.x, c1.y, c2.x, c2.y, top.x, top.y)
                val c3 = pt(0.60f, 0.30f); val c4 = pt(0.73f, 0.55f); val b = pt(0.64f, 0.79f)
                cubicTo(c3.x, c3.y, c4.x, c4.y, b.x, b.y)
                close()
            }
            shape(body)
            drawLine(detail, pt(0.44f, 0.48f), pt(0.57f, 0.36f), strokeWidth = size * 0.035f, cap = StrokeCap.Round)
            ball(0.5f, 0.17f, 0.045f)
        }
        PieceType.QUEEN -> {
            shape(poly(0.30f, 0.79f, 0.21f, 0.33f, 0.37f, 0.55f, 0.40f, 0.24f, 0.5f, 0.52f, 0.60f, 0.24f, 0.63f, 0.55f, 0.79f, 0.33f, 0.70f, 0.79f))
            listOf(0.21f to 0.30f, 0.40f to 0.21f, 0.60f to 0.21f, 0.79f to 0.30f).forEach { (x, y) -> ball(x, y, 0.045f) }
        }
        PieceType.KING -> {
            shape(poly(0.31f, 0.79f, 0.27f, 0.50f, 0.40f, 0.40f, 0.60f, 0.40f, 0.73f, 0.50f, 0.69f, 0.79f))
            shape(poly(0.465f, 0.40f, 0.465f, 0.27f, 0.40f, 0.27f, 0.40f, 0.21f, 0.465f, 0.21f, 0.465f, 0.12f,
                0.535f, 0.12f, 0.535f, 0.21f, 0.60f, 0.21f, 0.60f, 0.27f, 0.535f, 0.27f, 0.535f, 0.40f))
        }
    }
    shape(base)
}
