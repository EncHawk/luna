package app.luna.chess.coach.chess

import app.luna.chess.coach.Constants

/** Thrown where the desktop SEE throws a plain `Error` (not an AppError). */
class SeeException(message: String) : RuntimeException(message)

/** The move fields SEE reads. */
data class SeeMove(val from: String, val to: String, val flags: List<String>, val promotion: String? = null) {
    companion object {
        fun of(move: Move) = SeeMove(move.from, move.to, move.flags, move.promotion)
    }
}

data class CaptureGain(val from: String, val gain: Int)

/**
 * Port of server/chess/see.ts: least-valuable legal capturers, recomputed occupancy for x-rays, then
 * optional-capture backpropagation. Values are in pawns; the king counts 1000.
 */
object See {
    private fun value(type: String): Int = if (type == "k") 1000 else Constants.PIECE_VALUES.getValue(type)

    fun afterMove(pieces: List<LocatedPiece>, move: SeeMove): List<LocatedPiece> {
        val mover = pieces.first { it.square == move.from }
        val ep = if (MoveFlag.EN_PASSANT in move.flags) "${move.to[0]}${move.from[1]}" else null
        return pieces.filter { it.square != move.from && it.square != move.to && it.square != ep } +
            mover.copy(square = move.to, type = move.promotion ?: mover.type)
    }

    fun see(pieces: List<LocatedPiece>, move: Move): Int = see(pieces, SeeMove.of(move))

    fun see(pieces: List<LocatedPiece>, move: SeeMove): Int {
        val mover = pieces.firstOrNull { it.square == move.from } ?: throw SeeException("SEE needs a piece on the source square")
        if (MoveFlag.CASTLE in move.flags) return 0
        val victim = pieces.firstOrNull { it.square == move.to }
        if (victim?.color == mover.color || victim?.type == "k") throw SeeException("Invalid SEE target")
        val gains = arrayListOf(
            (if (MoveFlag.EN_PASSANT in move.flags) 1 else if (victim != null) value(victim.type) else 0) +
                (if (move.promotion != null) value(move.promotion) - 1 else 0),
        )
        var board = afterMove(pieces, move)
        var side = mover.color.opposite
        if (!Attacks.kingSafe(board, mover.color)) throw SeeException("SEE move leaves its king in check")
        while (true) {
            val candidates = board.filter { it.color == side && Attacks.attacks(board, it.square, move.to) }
                .sortedWith(compareBy<LocatedPiece>({ value(it.type) }, { it.square }))
            var next: List<LocatedPiece>? = null
            var promotionGain = 0
            for (p in candidates) {
                val promotion = if (p.type == "p" && Attacks.rank(move.to) in listOf(0, 7)) "q" else null
                val trial = afterMove(board, SeeMove(p.square, move.to, listOf(MoveFlag.CAPTURE), promotion))
                if (Attacks.kingSafe(trial, side)) { next = trial; promotionGain = if (promotion != null) 8 else 0; break }
            }
            if (next == null) break
            gains.add(value(board.first { it.square == move.to }.type) + promotionGain - gains.last())
            board = next
            side = side.opposite
            if (board.first { it.square == move.to }.type == "k") break
        }
        for (i in gains.size - 1 downTo 1) gains[i - 1] = -maxOf(-gains[i - 1], gains[i])
        return gains[0]
    }

    fun captureGains(pieces: List<LocatedPiece>, target: String): List<CaptureGain> {
        val victim = pieces.firstOrNull { it.square == target }
        if (victim == null || victim.type == "k") return emptyList()
        return pieces.filter { it.color != victim.color && Attacks.attacks(pieces, it.square, target) }.mapNotNull { p ->
            val promotion = if (p.type == "p" && Attacks.rank(target) in listOf(0, 7)) "q" else null
            try {
                CaptureGain(p.square, see(pieces, SeeMove(p.square, target, listOf(MoveFlag.CAPTURE), promotion)))
            } catch (ignored: SeeException) {
                null
            }
        }
    }
}
