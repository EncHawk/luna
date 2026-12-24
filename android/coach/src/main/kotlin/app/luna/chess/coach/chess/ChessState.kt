package app.luna.chess.coach.chess

/**
 * Mutable standard-chess state. Squares are 0..63 with a1 = 0 and h8 = 63. Pieces are packed ints:
 * role (1 pawn .. 6 king) plus [BLACK] for Black, 0 for empty. Castling rights are a bitmask of the rook squares
 * that may still castle. Legality is make-and-test against [attackersTo]; the rules match the desktop (chessops 0.15).
 */
internal class ChessState(
    val board: IntArray = IntArray(64),
    /** 0 = White, 1 = Black. */
    var turn: Int = WHITE,
    var castling: Long = 0L,
    var ep: Int = -1,
    var halfmoves: Long = 0,
    var fullmoves: Long = 1,
) {
    fun copy(): ChessState = ChessState(board.copyOf(), turn, castling, ep, halfmoves, fullmoves)

    fun occupied(): Long {
        var occ = 0L
        for (sq in 0 until 64) if (board[sq] != 0) occ = occ or (1L shl sq)
        return occ
    }

    fun colorMask(color: Int): Long {
        var mask = 0L
        for (sq in 0 until 64) {
            val p = board[sq]
            if (p != 0 && colorOf(p) == color) mask = mask or (1L shl sq)
        }
        return mask
    }

    fun kingOf(color: Int): Int {
        val king = KING or (if (color == BLACK_COLOR) BLACK else 0)
        for (sq in 0 until 64) if (board[sq] == king) return sq
        return -1
    }

    /**
     * Squares holding a [color] piece that attacks [sq], with slider rays blocked by [occ]. Pieces are read from the
     * board, so a piece whose bit is missing from [occ] still counts (and no longer blocks); an [occ] bit with no
     * piece blocks. Same semantics as chessops `kingAttackers`.
     */
    fun attackersTo(sq: Int, color: Int, occ: Long): Long {
        val bit = if (color == BLACK_COLOR) BLACK else 0
        var result = 0L
        for (t in KNIGHT_TARGETS[sq]) if (board[t] == (KNIGHT or bit)) result = result or (1L shl t)
        for (t in KING_TARGETS[sq]) if (board[t] == (KING or bit)) result = result or (1L shl t)
        // A pawn of `color` attacks sq from the squares a pawn of the other colour would attack from sq.
        for (t in PAWN_ATTACKS[1 - color][sq]) if (board[t] == (PAWN or bit)) result = result or (1L shl t)
        for (dir in 0 until 8) {
            val diagonal = dir >= 4
            for (t in RAYS[dir][sq]) {
                val p = board[t]
                if (p != 0 && colorOf(p) == color) {
                    val role = roleOf(p)
                    if (role == QUEEN || (diagonal && role == BISHOP) || (!diagonal && role == ROOK)) result = result or (1L shl t)
                }
                if (occ and (1L shl t) != 0L) break
            }
        }
        return result
    }

    fun checkers(): Long {
        val king = kingOf(turn)
        return if (king < 0) 0L else attackersTo(king, 1 - turn, occupied())
    }

    fun isCheck(): Boolean = checkers() != 0L

    // --- Move generation --------------------------------------------------------------------------------------

    /** All legal moves, packed with [Moves]. Castling is encoded as the king's two-square move with the castle flag. */
    fun legalMoves(): IntArray {
        val out = MoveList()
        val us = turn
        val them = 1 - us
        val ourBit = if (us == BLACK_COLOR) BLACK else 0
        val king = kingOf(us)
        for (from in 0 until 64) {
            val p = board[from]
            if (p == 0 || colorOf(p) != us) continue
            when (roleOf(p)) {
                PAWN -> pawnMoves(from, out)
                KNIGHT -> for (t in KNIGHT_TARGETS[from]) addIfNotOwn(from, t, out)
                KING -> for (t in KING_TARGETS[from]) addIfNotOwn(from, t, out)
                BISHOP -> slide(from, 4, 8, out)
                ROOK -> slide(from, 0, 4, out)
                QUEEN -> slide(from, 0, 8, out)
            }
        }
        // Keep only moves that leave our king safe.
        val legal = MoveList()
        for (i in 0 until out.size) {
            val move = out[i]
            if (isLegalNonCastle(move, king, them)) legal.add(move)
        }
        if (king >= 0) addCastling(king, us, ourBit, them, legal)
        return legal.toArray()
    }

    private fun addIfNotOwn(from: Int, to: Int, out: MoveList) {
        val t = board[to]
        if (t == 0 || colorOf(t) != turn) out.add(Moves.encode(from, to))
    }

    private fun slide(from: Int, dirStart: Int, dirEnd: Int, out: MoveList) {
        for (dir in dirStart until dirEnd) {
            for (t in RAYS[dir][from]) {
                val p = board[t]
                if (p == 0) out.add(Moves.encode(from, t))
                else {
                    if (colorOf(p) != turn) out.add(Moves.encode(from, t))
                    break
                }
            }
        }
    }

    private fun pawnMoves(from: Int, out: MoveList) {
        val us = turn
        val delta = if (us == WHITE) 8 else -8
        val step = from + delta
        if (step in 0..63 && board[step] == 0) {
            addPawn(from, step, 0, out)
            val canDouble = if (us == WHITE) from < 16 else from >= 48
            val double = step + delta
            if (canDouble && board[double] == 0) out.add(Moves.encode(from, double))
        }
        for (t in PAWN_ATTACKS[us][from]) {
            val p = board[t]
            if (p != 0 && colorOf(p) != us) addPawn(from, t, 0, out)
            else if (t == ep && p == 0) out.add(Moves.encode(from, t, flags = Moves.EN_PASSANT))
        }
    }

    private fun addPawn(from: Int, to: Int, flags: Int, out: MoveList) {
        if (to < 8 || to >= 56) {
            for (promo in intArrayOf(QUEEN, ROOK, BISHOP, KNIGHT)) out.add(Moves.encode(from, to, promo, flags))
        } else out.add(Moves.encode(from, to, 0, flags))
    }

    private fun isLegalNonCastle(move: Int, king: Int, them: Int): Boolean {
        if (king < 0) return true
        val from = Moves.from(move)
        val to = Moves.to(move)
        val moving = board[from]
        val captured = board[to]
        val epSquare = if (Moves.isEnPassant(move)) to + (if (turn == WHITE) -8 else 8) else -1
        val epPiece = if (epSquare >= 0) board[epSquare] else 0
        board[from] = 0
        board[to] = moving
        if (epSquare >= 0) board[epSquare] = 0
        val kingSq = if (from == king) to else king
        val safe = attackersTo(kingSq, them, occupied()) == 0L
        board[from] = moving
        board[to] = captured
        if (epSquare >= 0) board[epSquare] = epPiece
        return safe
    }

    private fun addCastling(king: Int, us: Int, ourBit: Int, them: Int, out: MoveList) {
        val backrank = if (us == WHITE) 0 else 56
        if (king != backrank + 4) return
        val occ = occupied()
        if (attackersTo(king, them, occ) != 0L) return
        for (side in 0..1) { // 0 = a-side (queenside), 1 = h-side (kingside)
            val rook = backrank + if (side == 0) 0 else 7
            if (castling and (1L shl rook) == 0L || board[rook] != (ROOK or ourBit)) continue
            val kingTo = backrank + if (side == 0) 2 else 6
            val rookTo = backrank + if (side == 0) 3 else 5
            // Path: squares the king and rook cross or land on, other than their own squares.
            var path = 0L
            for (sq in minOf(rook, rookTo)..maxOf(rook, rookTo)) path = path or (1L shl sq)
            for (sq in minOf(king, kingTo)..maxOf(king, kingTo)) path = path or (1L shl sq)
            path = path and (1L shl king).inv() and (1L shl rook).inv()
            if (path and occ != 0L) continue
            val occWithoutKing = occ and (1L shl king).inv()
            var ok = true
            val step = if (kingTo > king) 1 else -1
            var sq = king + step
            while (sq != kingTo) {
                if (attackersTo(sq, them, occWithoutKing) != 0L) { ok = false; break }
                sq += step
            }
            if (!ok) continue
            val after = occ xor (1L shl king) xor (1L shl rook) xor (1L shl rookTo)
            if (attackersTo(kingTo, them, after) != 0L) continue
            out.add(Moves.encode(king, kingTo, 0, Moves.CASTLE))
        }
    }

    // --- Playing moves ----------------------------------------------------------------------------------------

    /** Plays a legal move in place (the caller guarantees legality). */
    fun play(move: Int) {
        val from = Moves.from(move)
        val to = Moves.to(move)
        val us = turn
        val prevEp = ep
        ep = -1
        halfmoves += 1
        if (us == BLACK_COLOR) fullmoves += 1
        turn = 1 - us
        var piece = board[from]
        board[from] = 0
        var epCapture = false
        when (roleOf(piece)) {
            PAWN -> {
                halfmoves = 0
                if (to == prevEp) {
                    val capturedSq = to + (if (us == WHITE) -8 else 8)
                    epCapture = board[capturedSq] != 0
                    board[capturedSq] = 0
                }
                if (kotlin.math.abs(from - to) == 16 && from in 8..55) ep = (from + to) shr 1
                val promo = Moves.promotion(move)
                if (promo != 0) piece = promo or (piece and BLACK)
            }
            ROOK -> castling = castling and (1L shl from).inv()
            KING -> {
                if (Moves.isCastle(move)) {
                    val backrank = if (us == WHITE) 0 else 56
                    val kingSide = to > from
                    val rookFrom = backrank + if (kingSide) 7 else 0
                    val rookTo = backrank + if (kingSide) 5 else 3
                    val rook = board[rookFrom]
                    board[rookFrom] = 0
                    board[to] = piece
                    board[rookTo] = rook
                }
                val backrankMask = if (us == WHITE) 0xFFL else (0xFFL shl 56)
                castling = castling and backrankMask.inv()
            }
        }
        if (!Moves.isCastle(move)) {
            val captured = board[to]
            board[to] = piece
            if (captured != 0 || epCapture) {
                halfmoves = 0
                castling = castling and (1L shl to).inv()
            }
        }
    }

    // --- Status -----------------------------------------------------------------------------------------------

    private fun pieceMask(predicate: (Int) -> Boolean): Long {
        var mask = 0L
        for (sq in 0 until 64) if (board[sq] != 0 && predicate(board[sq])) mask = mask or (1L shl sq)
        return mask
    }

    fun hasInsufficientMaterial(color: Int): Boolean {
        val own = colorMask(color)
        val other = colorMask(1 - color)
        val pawns = pieceMask { roleOf(it) == PAWN }
        val rooksQueens = pieceMask { roleOf(it) == ROOK || roleOf(it) == QUEEN }
        val knights = pieceMask { roleOf(it) == KNIGHT }
        val bishops = pieceMask { roleOf(it) == BISHOP }
        val kingsQueens = pieceMask { roleOf(it) == KING || roleOf(it) == QUEEN }
        if (own and (pawns or rooksQueens) != 0L) return false
        if (own and knights != 0L) {
            return java.lang.Long.bitCount(own) <= 2 && (other and kingsQueens.inv()) == 0L
        }
        if (own and bishops != 0L) {
            val sameColor = (bishops and DARK_SQUARES) == 0L || (bishops and DARK_SQUARES.inv()) == 0L
            return sameColor && pawns == 0L && knights == 0L
        }
        return true
    }

    fun isInsufficientMaterial(): Boolean = hasInsufficientMaterial(WHITE) && hasInsufficientMaterial(BLACK_COLOR)

    /** The en passant square only when some legal capture uses it (chessops `legalEpSquare`), else -1. */
    fun legalEpSquare(): Int {
        if (ep < 0) return -1
        for (move in legalMoves()) if (Moves.isEnPassant(move)) return ep
        return -1
    }

    /** chessops `isImpossibleCheck` for standard chess. */
    fun isImpossibleCheck(): Boolean {
        val king = kingOf(turn)
        if (king < 0) return false
        val occ = occupied()
        val checkers = attackersTo(king, 1 - turn, occ)
        if (checkers == 0L) return false
        if (ep >= 0) {
            val pushedTo = ep xor 8
            val pushedFrom = ep xor 24
            if (java.lang.Long.bitCount(checkers) > 1) return true
            val first = java.lang.Long.numberOfTrailingZeros(checkers)
            val revealed = attackersTo(king, 1 - turn, (occ and (1L shl pushedTo).inv()) or (1L shl pushedFrom))
            return first != pushedTo && revealed != 0L
        }
        val count = java.lang.Long.bitCount(checkers)
        if (count > 2) return true
        if (count == 2) {
            val first = java.lang.Long.numberOfTrailingZeros(checkers)
            val last = 63 - java.lang.Long.numberOfLeadingZeros(checkers)
            if (line(first, last) and (1L shl king) != 0L) return true
        }
        val steppers = pieceMask { roleOf(it) == PAWN || roleOf(it) == KNIGHT || roleOf(it) == KING }
        return java.lang.Long.bitCount(checkers and steppers) > 1
    }

    companion object {
        const val WHITE = 0
        const val BLACK_COLOR = 1
        const val PAWN = 1
        const val KNIGHT = 2
        const val BISHOP = 3
        const val ROOK = 4
        const val QUEEN = 5
        const val KING = 6
        const val BLACK = 8

        fun roleOf(p: Int): Int = p and 7
        fun colorOf(p: Int): Int = if (p and BLACK != 0) BLACK_COLOR else WHITE

        const val ROLE_CHARS = " pnbrqk"
        fun roleChar(role: Int): Char = ROLE_CHARS[role]
        fun roleFromChar(c: Char): Int = ROLE_CHARS.indexOf(c.lowercaseChar()).let { if (it <= 0) 0 else it }

        fun squareName(sq: Int): String = "${'a' + (sq and 7)}${'1' + (sq shr 3)}"

        /** chessops `parseSquare`: exactly two characters a-h, 1-8; else -1. */
        fun parseSquare(s: String): Int {
            if (s.length != 2) return -1
            val file = s[0] - 'a'
            val rank = s[1] - '1'
            if (file !in 0..7 || rank !in 0..7) return -1
            return file + 8 * rank
        }

        /** a1 is dark. */
        val DARK_SQUARES: Long = run {
            var mask = 0L
            for (sq in 0 until 64) if (((sq and 7) + (sq shr 3)) % 2 == 0) mask = mask or (1L shl sq)
            mask
        }

        // Direction order: N, S, E, W (orthogonal), then NE, NW, SE, SW (diagonal).
        private val DIRS = arrayOf(intArrayOf(0, 1), intArrayOf(0, -1), intArrayOf(1, 0), intArrayOf(-1, 0),
            intArrayOf(1, 1), intArrayOf(-1, 1), intArrayOf(1, -1), intArrayOf(-1, -1))

        val RAYS: Array<Array<IntArray>> = Array(8) { dir ->
            Array(64) { sq ->
                val list = ArrayList<Int>()
                var f = (sq and 7) + DIRS[dir][0]
                var r = (sq shr 3) + DIRS[dir][1]
                while (f in 0..7 && r in 0..7) { list.add(f + 8 * r); f += DIRS[dir][0]; r += DIRS[dir][1] }
                list.toIntArray()
            }
        }

        private fun leaper(offsets: Array<IntArray>): Array<IntArray> = Array(64) { sq ->
            offsets.mapNotNull { (df, dr) ->
                val f = (sq and 7) + df
                val r = (sq shr 3) + dr
                if (f in 0..7 && r in 0..7) f + 8 * r else null
            }.toIntArray()
        }

        val KNIGHT_TARGETS = leaper(arrayOf(intArrayOf(1, 2), intArrayOf(2, 1), intArrayOf(2, -1), intArrayOf(1, -2),
            intArrayOf(-1, -2), intArrayOf(-2, -1), intArrayOf(-2, 1), intArrayOf(-1, 2)))
        val KING_TARGETS = leaper(arrayOf(intArrayOf(1, 0), intArrayOf(1, 1), intArrayOf(0, 1), intArrayOf(-1, 1),
            intArrayOf(-1, 0), intArrayOf(-1, -1), intArrayOf(0, -1), intArrayOf(1, -1)))
        /** PAWN_ATTACKS[color][sq]: squares a pawn of that colour on sq attacks. */
        val PAWN_ATTACKS = arrayOf(
            leaper(arrayOf(intArrayOf(-1, 1), intArrayOf(1, 1))),
            leaper(arrayOf(intArrayOf(-1, -1), intArrayOf(1, -1))),
        )

        /** The full board line through a and b when they share a rank, file or diagonal; else 0. */
        fun line(a: Int, b: Int): Long {
            if (a == b) return 0L
            val df = (b and 7) - (a and 7)
            val dr = (b shr 3) - (a shr 3)
            val aligned = df == 0 || dr == 0 || kotlin.math.abs(df) == kotlin.math.abs(dr)
            if (!aligned) return 0L
            val sf = Integer.signum(df)
            val sr = Integer.signum(dr)
            var mask = 1L shl a
            for (sign in intArrayOf(1, -1)) {
                var f = (a and 7) + sf * sign
                var r = (a shr 3) + sr * sign
                while (f in 0..7 && r in 0..7) { mask = mask or (1L shl (f + 8 * r)); f += sf * sign; r += sr * sign }
            }
            return mask
        }
    }
}

/** Packed move: from (6 bits), to (6 bits), promotion role (3 bits), flags. */
internal object Moves {
    const val CASTLE = 1
    const val EN_PASSANT = 2

    fun encode(from: Int, to: Int, promotion: Int = 0, flags: Int = 0): Int = from or (to shl 6) or (promotion shl 12) or (flags shl 15)
    fun from(move: Int): Int = move and 63
    fun to(move: Int): Int = (move shr 6) and 63
    fun promotion(move: Int): Int = (move shr 12) and 7
    fun isCastle(move: Int): Boolean = (move shr 15) and CASTLE != 0
    fun isEnPassant(move: Int): Boolean = (move shr 15) and EN_PASSANT != 0

    fun uci(move: Int): String {
        val promo = promotion(move)
        return ChessState.squareName(from(move)) + ChessState.squareName(to(move)) +
            (if (promo != 0) ChessState.roleChar(promo).toString() else "")
    }
}

internal class MoveList {
    private var data = IntArray(64)
    var size = 0
        private set

    fun add(move: Int) {
        if (size == data.size) data = data.copyOf(size * 2)
        data[size++] = move
    }

    operator fun get(i: Int): Int = data[i]
    fun toArray(): IntArray = data.copyOf(size)
}
