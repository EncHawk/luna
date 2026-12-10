package app.luna.chess.coach.chess

/** Desktop-shaped chess types (shared/types.ts); field names match the desktop JSON. */
enum class Color(val code: String) {
    WHITE("w"), BLACK("b");

    val opposite: Color get() = if (this == WHITE) BLACK else WHITE

    companion object {
        fun of(code: String): Color = when (code) {
            "w" -> WHITE
            "b" -> BLACK
            else -> throw IllegalArgumentException("Unknown color $code")
        }
    }
}

/** `type` is one of p, n, b, r, q, k. */
data class Piece(val type: String, val color: Color)

data class LocatedPiece(val square: String, val type: String, val color: Color)

object MoveFlag {
    const val CAPTURE = "capture"
    const val CHECK = "check"
    const val MATE = "mate"
    const val CASTLE = "castle"
    const val EN_PASSANT = "enPassant"
    const val PROMOTION = "promotion"
}

/** A legal move. Castling is always the king's two-square move (`e1g1`), never king-takes-rook. */
data class Move(
    val uci: String,
    val san: String,
    val from: String,
    val to: String,
    val flags: List<String>,
    val captured: String? = null,
    val promotion: String? = null,
)

data class Status(
    val check: Boolean,
    val checkmate: Boolean,
    val stalemate: Boolean,
    val insufficientMaterial: Boolean,
    val fiftyMoveRule: Boolean,
)

data class Material(
    val white: Int,
    val black: Int,
    val balance: Int,
    val counts: Map<Color, Map<String, Int>>,
)

data class ViewStatus(
    val check: Boolean,
    val checkmate: Boolean,
    val stalemate: Boolean,
    val insufficientMaterial: Boolean,
    val fiftyMove: Boolean,
)

data class ViewMaterial(val white: Int, val black: Int, val balance: Int)

data class ViewPiece(val sq: String, val type: String, val color: Color)

data class PositionView(
    val fen: String,
    val turn: Color,
    val moveNumber: Long,
    /** Eight rank strings from rank 8 to rank 1; `.` is empty, upper case is White. */
    val board: List<String>,
    val pieces: List<ViewPiece>,
    val legalMoves: List<Move>,
    val status: ViewStatus,
    val material: ViewMaterial,
)

data class FenWarning(val code: String, val message: String)

data class FenImport(val position: Position, val warnings: List<FenWarning>)
