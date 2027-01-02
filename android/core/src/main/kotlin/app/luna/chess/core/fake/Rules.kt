package app.luna.chess.core.fake

import app.luna.chess.core.model.GameStatus
import app.luna.chess.core.model.Material
import app.luna.chess.core.model.Move
import app.luna.chess.core.model.Piece
import app.luna.chess.core.model.PieceType
import app.luna.chess.core.model.PieceType.BISHOP
import app.luna.chess.core.model.PieceType.KING
import app.luna.chess.core.model.PieceType.KNIGHT
import app.luna.chess.core.model.PieceType.PAWN
import app.luna.chess.core.model.PieceType.QUEEN
import app.luna.chess.core.model.PieceType.ROOK
import app.luna.chess.core.model.Side
import app.luna.chess.core.model.Squares
import app.luna.chess.core.model.Squares.file
import app.luna.chess.core.model.Squares.of
import app.luna.chess.core.model.Squares.rank
import kotlin.math.abs

/** Compact position used by the fake rules. Not part of the public API: screens use PositionView. */
internal class Position(
    val board: Array<Piece?>,
    val turn: Side,
    val castling: String,
    val ep: Int?,
    val halfmove: Int,
    val fullmove: Int,
) {
    fun toFen(): String {
        val sb = StringBuilder()
        for (r in 7 downTo 0) {
            var empty = 0
            for (f in 0..7) {
                val p = board[of(f, r)]
                if (p == null) empty++ else { if (empty > 0) { sb.append(empty); empty = 0 }; sb.append(p.fenChar) }
            }
            if (empty > 0) sb.append(empty)
            if (r > 0) sb.append('/')
        }
        val rights = castling.ifEmpty { "-" }
        return "$sb ${turn.fenChar} $rights ${ep?.let(Squares::name) ?: "-"} $halfmove $fullmove"
    }
}

/**
 * Small, self-contained legal-move generator for the fake services (FEN in/out, castling, en passant,
 * promotion, SAN with disambiguation, mate/stalemate). Written from the rules of chess, not from any engine.
 */
internal object Rules {
    const val START_FEN = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1"

    private val KNIGHT_STEPS = listOf(1 to 2, 2 to 1, 2 to -1, 1 to -2, -1 to -2, -2 to -1, -2 to 1, -1 to 2)
    private val KING_STEPS = listOf(1 to 0, 1 to 1, 0 to 1, -1 to 1, -1 to 0, -1 to -1, 0 to -1, 1 to -1)
    private val ROOK_DIRS = listOf(1 to 0, -1 to 0, 0 to 1, 0 to -1)
    private val BISHOP_DIRS = listOf(1 to 1, 1 to -1, -1 to 1, -1 to -1)

    private data class Raw(val from: Int, val to: Int, val promo: PieceType?)

    /** Parses a FEN; throws IllegalArgumentException with a learner-readable reason. */
    fun parse(fen: String): Position {
        val parts = fen.trim().split(Regex("\\s+"))
        require(parts.isNotEmpty() && parts[0].isNotEmpty()) { "The FEN is empty" }
        val rows = parts[0].split('/')
        require(rows.size == 8) { "Piece placement needs 8 ranks separated by '/', found ${rows.size}" }
        val board = arrayOfNulls<Piece>(64)
        rows.forEachIndexed { i, row ->
            val r = 7 - i
            var f = 0
            for (c in row) {
                if (c.isDigit()) f += c - '0'
                else {
                    val piece = Piece.fromFenChar(c) ?: throw IllegalArgumentException("Unknown piece letter '$c' on rank ${r + 1}")
                    require(f < 8) { "Rank ${r + 1} has more than 8 squares" }
                    board[of(f, r)] = piece
                    f++
                }
            }
            require(f == 8) { "Rank ${r + 1} adds up to $f squares instead of 8" }
        }
        require(board.count { it == Piece(Side.WHITE, KING) } == 1) { "White needs exactly one king" }
        require(board.count { it == Piece(Side.BLACK, KING) } == 1) { "Black needs exactly one king" }
        require((0..7).none { board[it]?.type == PAWN } && (56..63).none { board[it]?.type == PAWN }) { "Pawns cannot stand on the first or last rank" }
        val turn = when (parts.getOrNull(1) ?: "w") { "w" -> Side.WHITE; "b" -> Side.BLACK; else -> throw IllegalArgumentException("Side to move must be w or b") }
        val castling = sanitizeCastling(board, parts.getOrNull(2) ?: "-")
        val ep = parts.getOrNull(3)?.takeIf { it != "-" }?.let { Squares.parse(it) ?: throw IllegalArgumentException("Bad en passant square '$it'") }
        val pos = Position(board, turn, castling, ep, parts.getOrNull(4)?.toIntOrNull() ?: 0, parts.getOrNull(5)?.toIntOrNull()?.coerceAtLeast(1) ?: 1)
        require(!inCheck(pos, turn.opposite)) { "The side not to move is in check" }
        return pos
    }

    /** Keeps only castling rights whose king and rook are still on their home squares. */
    fun sanitizeCastling(board: Array<Piece?>, rights: String): String = buildString {
        if ('K' in rights && board[4] == Piece(Side.WHITE, KING) && board[7] == Piece(Side.WHITE, ROOK)) append('K')
        if ('Q' in rights && board[4] == Piece(Side.WHITE, KING) && board[0] == Piece(Side.WHITE, ROOK)) append('Q')
        if ('k' in rights && board[60] == Piece(Side.BLACK, KING) && board[63] == Piece(Side.BLACK, ROOK)) append('k')
        if ('q' in rights && board[60] == Piece(Side.BLACK, KING) && board[56] == Piece(Side.BLACK, ROOK)) append('q')
    }

    fun attacked(p: Position, sq: Int, by: Side): Boolean {
        val f = file(sq); val r = rank(sq); val b = p.board
        val pr = if (by == Side.WHITE) r - 1 else r + 1
        if (pr in 0..7) for (df in intArrayOf(-1, 1)) {
            val nf = f + df
            if (nf in 0..7 && b[of(nf, pr)] == Piece(by, PAWN)) return true
        }
        for ((df, dr) in KNIGHT_STEPS) { val nf = f + df; val nr = r + dr; if (nf in 0..7 && nr in 0..7 && b[of(nf, nr)] == Piece(by, KNIGHT)) return true }
        for ((df, dr) in KING_STEPS) { val nf = f + df; val nr = r + dr; if (nf in 0..7 && nr in 0..7 && b[of(nf, nr)] == Piece(by, KING)) return true }
        fun ray(dirs: List<Pair<Int, Int>>, a: PieceType): Boolean {
            for ((df, dr) in dirs) {
                var nf = f + df; var nr = r + dr
                while (nf in 0..7 && nr in 0..7) {
                    val pc = b[of(nf, nr)]
                    if (pc != null) { if (pc.side == by && (pc.type == a || pc.type == QUEEN)) return true; break }
                    nf += df; nr += dr
                }
            }
            return false
        }
        return ray(ROOK_DIRS, ROOK) || ray(BISHOP_DIRS, BISHOP)
    }

    fun inCheck(p: Position, side: Side): Boolean {
        val king = p.board.indexOfFirst { it == Piece(side, KING) }
        return king >= 0 && attacked(p, king, side.opposite)
    }

    private fun pseudo(p: Position): List<Raw> {
        val out = ArrayList<Raw>(48)
        val b = p.board
        for (sq in 0 until 64) {
            val pc = b[sq] ?: continue
            if (pc.side != p.turn) continue
            val f = file(sq); val r = rank(sq)
            fun steps(list: List<Pair<Int, Int>>) {
                for ((df, dr) in list) {
                    val nf = f + df; val nr = r + dr
                    if (nf !in 0..7 || nr !in 0..7) continue
                    val t = of(nf, nr); val target = b[t]
                    if (target == null || target.side != pc.side) out += Raw(sq, t, null)
                }
            }
            fun slide(dirs: List<Pair<Int, Int>>) {
                for ((df, dr) in dirs) {
                    var nf = f + df; var nr = r + dr
                    while (nf in 0..7 && nr in 0..7) {
                        val t = of(nf, nr); val target = b[t]
                        if (target == null) out += Raw(sq, t, null)
                        else { if (target.side != pc.side) out += Raw(sq, t, null); break }
                        nf += df; nr += dr
                    }
                }
            }
            when (pc.type) {
                PAWN -> {
                    val dir = if (pc.side == Side.WHITE) 1 else -1
                    val start = if (pc.side == Side.WHITE) 1 else 6
                    val last = if (pc.side == Side.WHITE) 7 else 0
                    fun add(to: Int) {
                        if (rank(to) == last) listOf(QUEEN, ROOK, BISHOP, KNIGHT).forEach { out += Raw(sq, to, it) } else out += Raw(sq, to, null)
                    }
                    val r1 = r + dir
                    if (r1 in 0..7) {
                        val one = of(f, r1)
                        if (b[one] == null) {
                            add(one)
                            if (r == start) { val two = of(f, r + 2 * dir); if (b[two] == null) out += Raw(sq, two, null) }
                        }
                        for (df in intArrayOf(-1, 1)) {
                            val nf = f + df
                            if (nf !in 0..7) continue
                            val t = of(nf, r1); val target = b[t]
                            if ((target != null && target.side != pc.side) || t == p.ep) add(t)
                        }
                    }
                }
                KNIGHT -> steps(KNIGHT_STEPS)
                BISHOP -> slide(BISHOP_DIRS)
                ROOK -> slide(ROOK_DIRS)
                QUEEN -> slide(ROOK_DIRS + BISHOP_DIRS)
                KING -> {
                    steps(KING_STEPS)
                    val enemy = pc.side.opposite
                    val home = if (pc.side == Side.WHITE) 4 else 60
                    if (sq == home && !attacked(p, home, enemy)) {
                        val (k, q) = if (pc.side == Side.WHITE) 'K' to 'Q' else 'k' to 'q'
                        val rook = Piece(pc.side, ROOK)
                        if (k in p.castling && b[home + 1] == null && b[home + 2] == null && b[home + 3] == rook &&
                            !attacked(p, home + 1, enemy) && !attacked(p, home + 2, enemy)) out += Raw(home, home + 2, null)
                        if (q in p.castling && b[home - 1] == null && b[home - 2] == null && b[home - 3] == null && b[home - 4] == rook &&
                            !attacked(p, home - 1, enemy) && !attacked(p, home - 2, enemy)) out += Raw(home, home - 2, null)
                    }
                }
            }
        }
        return out
    }

    private fun applyRaw(p: Position, m: Raw): Position {
        val b = p.board.copyOf()
        val pc = b[m.from]!!
        val captured = b[m.to]
        b[m.from] = null
        var capture = captured != null
        if (pc.type == PAWN && m.to == p.ep && captured == null && file(m.from) != file(m.to)) {
            b[of(file(m.to), rank(m.from))] = null; capture = true
        }
        if (pc.type == KING && abs(file(m.to) - file(m.from)) == 2) {
            val r = rank(m.from)
            if (file(m.to) == 6) { b[of(5, r)] = b[of(7, r)]; b[of(7, r)] = null } else { b[of(3, r)] = b[of(0, r)]; b[of(0, r)] = null }
        }
        b[m.to] = if (m.promo != null) Piece(pc.side, m.promo) else pc
        var ep: Int? = null
        if (pc.type == PAWN && abs(rank(m.to) - rank(m.from)) == 2) {
            val square = of(file(m.from), (rank(m.from) + rank(m.to)) / 2)
            val enemyPawn = Piece(pc.side.opposite, PAWN)
            val f = file(m.to)
            if ((f > 0 && b[of(f - 1, rank(m.to))] == enemyPawn) || (f < 7 && b[of(f + 1, rank(m.to))] == enemyPawn)) ep = square
        }
        var rights = p.castling
        if (pc.type == KING) rights = rights.filterNot { if (pc.side == Side.WHITE) it.isUpperCase() else it.isLowerCase() }
        for ((corner, right) in listOf(0 to 'Q', 7 to 'K', 56 to 'q', 63 to 'k')) if (m.from == corner || m.to == corner) rights = rights.replace(right.toString(), "")
        return Position(
            b, p.turn.opposite, rights, ep,
            if (pc.type == PAWN || capture) 0 else p.halfmove + 1,
            if (p.turn == Side.BLACK) p.fullmove + 1 else p.fullmove,
        )
    }

    fun apply(p: Position, move: Move): Position = applyRaw(p, Raw(move.from, move.to, move.promotion))

    private fun legalRaw(p: Position): List<Raw> = pseudo(p).filter { !inCheck(applyRaw(p, it), p.turn) }

    fun hasLegalMove(p: Position): Boolean = pseudo(p).any { !inCheck(applyRaw(p, it), p.turn) }

    fun legalMoves(p: Position): List<Move> {
        val raws = legalRaw(p)
        return raws.map { toMove(p, it, raws) }
    }

    private fun toMove(p: Position, m: Raw, all: List<Raw>): Move {
        val pc = p.board[m.from]!!
        val castle = pc.type == KING && abs(file(m.to) - file(m.from)) == 2
        val capture = p.board[m.to] != null || (pc.type == PAWN && m.to == p.ep && file(m.from) != file(m.to))
        val base = when {
            castle -> if (file(m.to) == 6) "O-O" else "O-O-O"
            pc.type == PAWN -> (if (capture) "${'a' + file(m.from)}x" else "") + Squares.name(m.to) +
                (m.promo?.let { "=${it.letter.uppercaseChar()}" } ?: "")
            else -> {
                val rivals = all.filter { it.to == m.to && it.from != m.from && p.board[it.from] == pc }
                val dis = when {
                    rivals.isEmpty() -> ""
                    rivals.none { file(it.from) == file(m.from) } -> "${'a' + file(m.from)}"
                    rivals.none { rank(it.from) == rank(m.from) } -> "${rank(m.from) + 1}"
                    else -> Squares.name(m.from)
                }
                "${pc.type.letter.uppercaseChar()}$dis${if (capture) "x" else ""}${Squares.name(m.to)}"
            }
        }
        val after = applyRaw(p, m)
        val check = inCheck(after, after.turn)
        val mate = check && !hasLegalMove(after)
        val uci = Squares.name(m.from) + Squares.name(m.to) + (m.promo?.letter ?: "")
        val captured = p.board[m.to]?.type ?: if (capture) PAWN else null
        return Move(uci, base + if (mate) "#" else if (check) "+" else "", m.from, m.to, m.promo, capture, check, mate, castle, captured)
    }

    fun material(p: Position): Material = Material(
        p.board.filterNotNull().filter { it.side == Side.WHITE }.sumOf { it.type.value },
        p.board.filterNotNull().filter { it.side == Side.BLACK }.sumOf { it.type.value },
    )

    fun status(p: Position, legal: List<Move>): GameStatus {
        val check = inCheck(p, p.turn)
        if (legal.isEmpty()) return if (check) GameStatus.CHECKMATE else GameStatus.STALEMATE
        val pieces = p.board.filterNotNull().filter { it.type != KING }
        if (pieces.none { it.type == PAWN || it.type == ROOK || it.type == QUEEN } && pieces.size <= 1) return GameStatus.INSUFFICIENT_MATERIAL
        if (p.halfmove >= 100) return GameStatus.FIFTY_MOVE
        return GameStatus.ONGOING
    }
}
