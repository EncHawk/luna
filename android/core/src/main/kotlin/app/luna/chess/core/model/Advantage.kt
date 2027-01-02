package app.luna.chess.core.model

/** What [side] has more of on the board than the other side: pieces, strongest first, and [points] when it is ahead (else 0). */
data class Advantage(val side: Side, val pieces: List<PieceType>, val points: Int) {
    /** "White: queen, 2 pawns more, 11 points ahead", for people who listen to the screen; empty when there is nothing to say. */
    val label: String
        get() = listOfNotNull(
            pieces.groupingBy { it }.eachCount().entries.joinToString { (type, n) -> type.name.lowercase().let { if (n == 1) it else "$n ${it}s" } }.ifEmpty { null }?.let { "$it more" },
            if (points > 0) "$points ${if (points == 1) "point" else "points"} ahead" else null,
        ).joinToString().let { if (it.isEmpty()) it else "${side.label}: $it" }

    companion object {
        private val ORDER = listOf(PieceType.QUEEN, PieceType.ROOK, PieceType.BISHOP, PieceType.KNIGHT, PieceType.PAWN)

        /** Equal pieces cancel out, so a queen for a rook leaves a queen on one side and a rook on the other. */
        fun of(board: List<Piece?>, side: Side): Advantage {
            fun more(type: PieceType): Int = board.count { it?.type == type && it.side == side } - board.count { it?.type == type && it.side != side }
            val points: Int = ORDER.map { it.value * more(it) }.sum()
            return Advantage(side, ORDER.flatMap { type -> List(more(type).coerceAtLeast(0)) { type } }, points.coerceAtLeast(0))
        }
    }
}
