package app.luna.chess.ui.board

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.PathParser
import app.luna.chess.core.model.Piece
import app.luna.chess.core.model.PieceType
import app.luna.chess.core.model.Side

/** BODY: filled and outlined. LINE: a detail stroke. DOT: a detail fill. */
private enum class Ink { BODY, LINE, DOT }

/** Luna's own piece set on a 100-unit grid, the same drawings as the desktop's `web/assets/pieces`. */
private val SHAPES: Map<PieceType, List<Pair<Ink, Path>>> by lazy(LazyThreadSafetyMode.NONE) {
    mapOf(
        PieceType.PAWN to listOf(
            Ink.BODY to "M41 48h18l5 25H36z",
            Ink.BODY to "M37 35a13 13 0 1 0 26 0a13 13 0 1 0 -26 0Z",
            Ink.BODY to "M39.5 46h21a3.5 3.5 0 0 1 3.5 3.5v0a3.5 3.5 0 0 1 -3.5 3.5h-21a3.5 3.5 0 0 1 -3.5 -3.5v-0a3.5 3.5 0 0 1 3.5 -3.5Z",
            Ink.BODY to "M24 78c0-3 2-5 5-5h42c3 0 5 2 5 5v7c0 3-2 4-4 4H28c-2 0-4-1-4-4z",
        ),
        PieceType.KNIGHT to listOf(
            Ink.BODY to "M33 73c0-13 13-17 15-27-6 5-12 5-16 9-3 3-8 2-10-2l-2-4c-1-2 0-4 1-6l13-18 3-11c1-2 3-3 5-1l6 6c20 2 31 17 29 37l-2 17z",
            Ink.DOT to "M38.8 32a3.2 3.2 0 1 0 6.4 0a3.2 3.2 0 1 0 -6.4 0Z",
            Ink.LINE to "M60 31c7 7 9 16 8 28",
            Ink.BODY to "M24 78c0-3 2-5 5-5h42c3 0 5 2 5 5v7c0 3-2 4-4 4H28c-2 0-4-1-4-4z",
        ),
        PieceType.BISHOP to listOf(
            Ink.BODY to "M42 58h16l6 15H36z",
            Ink.BODY to "M50 20c11 8 19 17 19 27 0 9-8 14-19 14s-19-5-19-14c0-10 8-19 19-27z",
            Ink.BODY to "M44 16a6 6 0 1 0 12 0a6 6 0 1 0 -12 0Z",
            Ink.LINE to "M56 32 46 46",
            Ink.BODY to "M24 78c0-3 2-5 5-5h42c3 0 5 2 5 5v7c0 3-2 4-4 4H28c-2 0-4-1-4-4z",
        ),
        PieceType.ROOK to listOf(
            Ink.BODY to "M36 44h28l3 29H33z",
            Ink.BODY to "M28 19c0-2 1-3 3-3h6c2 0 3 1 3 3v6h5v-6c0-2 1-3 3-3h4c2 0 3 1 3 3v6h5v-6c0-2 1-3 3-3h6c2 0 3 1 3 3v19c0 5-3 8-8 8H36c-5 0-8-3-8-8z",
            Ink.BODY to "M24 78c0-3 2-5 5-5h42c3 0 5 2 5 5v7c0 3-2 4-4 4H28c-2 0-4-1-4-4z",
        ),
        PieceType.QUEEN to listOf(
            Ink.BODY to "M22 34c10 9 14 7 17-9 4 10 7 10 11-7 4 17 7 17 11 7 3 16 7 18 17 9l-9 39H31z",
            Ink.BODY to "M14 30a6 6 0 1 0 12 0a6 6 0 1 0 -12 0Z",
            Ink.BODY to "M32 20a6 6 0 1 0 12 0a6 6 0 1 0 -12 0Z",
            Ink.BODY to "M56 20a6 6 0 1 0 12 0a6 6 0 1 0 -12 0Z",
            Ink.BODY to "M74 30a6 6 0 1 0 12 0a6 6 0 1 0 -12 0Z",
            Ink.BODY to "M44 15a6 6 0 1 0 12 0a6 6 0 1 0 -12 0Z",
            Ink.LINE to "M34 62h32",
            Ink.BODY to "M24 78c0-3 2-5 5-5h42c3 0 5 2 5 5v7c0 3-2 4-4 4H28c-2 0-4-1-4-4z",
        ),
        PieceType.KING to listOf(
            Ink.BODY to "M46 9h8v8h8v8h-8v13h-8V25h-8v-8h8z",
            Ink.BODY to "M50 43c5-8 15-11 23-7 9 5 9 15 4 22L68 73H32l-9-15c-5-7-5-17 4-22 8-4 18-1 23 7z",
            Ink.LINE to "M50 45v14M34 64h32",
            Ink.BODY to "M24 78c0-3 2-5 5-5h42c3 0 5 2 5 5v7c0 3-2 4-4 4H28c-2 0-4-1-4-4z",
        ),
    ).mapValues { (_, parts) -> parts.map { (ink, d) -> ink to PathParser().parsePathString(d).toPath() } }
}

private val OUTLINE = Stroke(width = 4f, join = StrokeJoin.Round, cap = StrokeCap.Round)

fun DrawScope.drawPiece(piece: Piece, topLeft: Offset, size: Float) {
    val white = piece.side == Side.WHITE
    val fill = if (white) Color.White else Color(0xFF403C4D)
    val line = if (white) Color(0xFF2A2638) else Color(0xFF15131C)
    val detail = if (white) Color(0xFF2A2638) else Color(0xFFB9B4CC)
    drawPiece(piece.type, topLeft, size, fill, line, detail)
}

/** The same drawings in any colours, for pictures rather than boards. */
fun DrawScope.drawPiece(type: PieceType, topLeft: Offset, size: Float, fill: Color, line: Color, detail: Color = line) {
    withTransform({ translate(topLeft.x, topLeft.y); scale(size / 100f, size / 100f, Offset.Zero) }) {
        SHAPES.getValue(type).forEach { (ink, path) ->
            when (ink) {
                Ink.BODY -> { drawPath(path, fill); drawPath(path, line, style = OUTLINE) }
                Ink.LINE -> drawPath(path, detail, style = OUTLINE)
                Ink.DOT -> drawPath(path, detail)
            }
        }
    }
}
