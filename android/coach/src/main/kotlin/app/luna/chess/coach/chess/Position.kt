package app.luna.chess.coach.chess

import app.luna.chess.coach.Constants
import app.luna.chess.coach.FenError
import app.luna.chess.coach.LunaError
import app.luna.chess.coach.chess.ChessState.Companion.KING
import app.luna.chess.coach.chess.ChessState.Companion.PAWN
import app.luna.chess.coach.chess.ChessState.Companion.WHITE
import app.luna.chess.coach.chess.ChessState.Companion.colorOf
import app.luna.chess.coach.chess.ChessState.Companion.roleChar
import app.luna.chess.coach.chess.ChessState.Companion.roleOf
import app.luna.chess.coach.chess.ChessState.Companion.squareName

/** Immutable position. Port of server/chess/position.ts; the only public way to read or change chess state. */
class Position private constructor(private val state: ChessState) {

    companion object {
        /** Loose import (user input): fills defaults and repairs fields, dropping the warnings. */
        fun fromFen(text: String): Position = Position(Fen.read(text, loose = true).state)

        /** Strict FEN, as the engine and stored data use. */
        fun fromStrictFen(text: String): Position = Position(Fen.read(text, loose = false).state)

        fun importFen(text: String): FenImport {
            val read = Fen.read(text, loose = true)
            return FenImport(Position(read.state), read.warnings)
        }

        /** UCI input stays single-line and strict, independent of tolerant imports. */
        fun canonicalEngineFen(text: String): String = Fen.serialize(Fen.read(text, loose = false).state)

        fun start(): Position = fromStrictFen(Constants.START_FEN)

        private val SAN_REGEX = Regex("([NBRQK])?([a-h])?([1-8])?[-x]?([a-h][1-8])(?:=?([nbrqkNBRQK]))?[+#]?")
    }

    val turn: Color get() = if (state.turn == WHITE) Color.WHITE else Color.BLACK

    val halfmoves: Long get() = state.halfmoves
    val fullmoves: Long get() = state.fullmoves

    private val fenCache: String by lazy { Fen.serialize(state) }
    fun fen(): String = fenCache

    private val rawMoves: IntArray by lazy { state.legalMoves() }

    private val movesCache: List<Move> by lazy {
        rawMoves.map { toMove(it) }.sortedBy { it.uci }
    }

    /** Legal moves sorted by UCI string. Castling is the king's two-square move; promotions list q, r, b, n. */
    fun legalMoves(): List<Move> = movesCache

    /** Number of legal moves without building SAN (perft and quick checks). */
    internal fun legalMoveCount(): Int = rawMoves.size

    private fun toMove(raw: Int): Move {
        val from = Moves.from(raw)
        val to = Moves.to(raw)
        val castle = Moves.isCastle(raw)
        val enPassant = Moves.isEnPassant(raw)
        val promotion = Moves.promotion(raw)
        val san = san(raw)
        val flags = ArrayList<String>(3)
        val captured: String? = when {
            enPassant -> "p"
            castle -> null
            state.board[to] != 0 -> roleChar(roleOf(state.board[to])).toString()
            else -> null
        }
        if (captured != null) flags.add(MoveFlag.CAPTURE)
        if (san.endsWith("+") || san.endsWith("#")) flags.add(MoveFlag.CHECK)
        if (san.endsWith("#")) flags.add(MoveFlag.MATE)
        if (castle) flags.add(MoveFlag.CASTLE)
        if (enPassant) flags.add(MoveFlag.EN_PASSANT)
        val promo = if (promotion != 0) roleChar(promotion).toString() else null
        if (promo != null) flags.add(MoveFlag.PROMOTION)
        return Move(Moves.uci(raw), san, squareName(from), squareName(to), flags, captured, promo)
    }

    /** Standard algebraic notation with chessops disambiguation and check/mate suffixes. */
    private fun san(raw: Int): String {
        val from = Moves.from(raw)
        val to = Moves.to(raw)
        val piece = state.board[from]
        val role = roleOf(piece)
        val sb = StringBuilder()
        if (role == KING && Moves.isCastle(raw)) {
            sb.append(if (to > from) "O-O" else "O-O-O")
        } else {
            val capture = state.board[to] != 0 || (role == PAWN && (from and 7) != (to and 7))
            if (role != PAWN) {
                sb.append(roleChar(role).uppercaseChar())
                // Other pieces of the same role that can also legally reach `to`.
                var others = 0L
                for (other in rawMoves) {
                    val otherFrom = Moves.from(other)
                    if (Moves.to(other) == to && otherFrom != from && state.board[otherFrom] == piece) others = others or (1L shl otherFrom)
                }
                if (others != 0L) {
                    var row = false
                    var column = others and (0xFFL shl (8 * (from shr 3))) != 0L
                    if (others and (0x0101010101010101L shl (from and 7)) != 0L) row = true else column = true
                    if (column) sb.append('a' + (from and 7))
                    if (row) sb.append('1' + (from shr 3))
                }
            } else if (capture) sb.append('a' + (from and 7))
            if (capture) sb.append('x')
            sb.append(squareName(to))
            val promo = Moves.promotion(raw)
            if (promo != 0) sb.append('=').append(roleChar(promo).uppercaseChar())
        }
        val after = state.copy()
        after.play(raw)
        if (after.isCheck()) sb.append(if (after.legalMoves().isEmpty()) "#" else "+")
        return sb.toString()
    }

    /** Plays a legal UCI move. Throws `illegal_move`, or `bad_counter` when a clock leaves the safe-integer range. */
    fun play(uci: String): Position {
        val raw = rawMoves.firstOrNull { Moves.uci(it) == uci }
            ?: throw LunaError("illegal_move", "Move $uci is not legal in this position", mapOf("move" to uci))
        val next = state.copy()
        next.play(raw)
        if (next.halfmoves > Constants.MAX_SAFE_INTEGER || next.fullmoves > Constants.MAX_SAFE_INTEGER) {
            throw FenError("bad_counter", "Move would exceed the supported counter range")
        }
        return Position(next)
    }

    /** Plays without SAN or overflow checks; perft only. */
    internal fun playRaw(raw: Int): Position = Position(state.copy().also { it.play(raw) })

    internal fun rawLegalMoves(): IntArray = rawMoves

    /**
     * Reads a SAN token the way the desktop PGN importer does (chessops `parseSan`): `=` and `x` are optional, the
     * promotion letter may be lower case, check marks are ignored, castling is exactly `O-O`/`O-O-O` (optionally with
     * `+`/`#`). Returns the UCI of the unique legal move, or null when the token is illegal or ambiguous.
     */
    fun parseSan(san: String): String? {
        val match = SAN_REGEX.matchEntire(san)
        if (match == null) {
            val kingSide = when (san) {
                "O-O", "O-O+", "O-O#" -> true
                "O-O-O", "O-O-O+", "O-O-O#" -> false
                else -> return null
            }
            val raw = rawMoves.firstOrNull { Moves.isCastle(it) && (Moves.to(it) > Moves.from(it)) == kingSide } ?: return null
            return Moves.uci(raw)
        }
        val (roleText, fileText, rankText, toText, promoText) = match.destructured
        val role = if (roleText.isEmpty()) PAWN else ChessState.roleFromChar(roleText[0])
        val to = ChessState.parseSquare(toText)
        val promotion = if (promoText.isEmpty()) 0 else ChessState.roleFromChar(promoText[0])
        val backrank = to < 8 || to >= 56
        if ((promotion != 0) != (role == PAWN && backrank)) return null
        if (promotion == KING) return null
        val file = when {
            fileText.isNotEmpty() -> fileText[0] - 'a'
            role == PAWN -> to and 7
            else -> -1
        }
        val rank = if (rankText.isNotEmpty()) rankText[0] - '1' else -1
        var from = -1
        for (raw in rawMoves) {
            if (Moves.isCastle(raw) || Moves.to(raw) != to) continue
            val f = Moves.from(raw)
            if (roleOf(state.board[f]) != role) continue
            if (file >= 0 && (f and 7) != file) continue
            if (rank >= 0 && (f shr 3) != rank) continue
            if (from >= 0 && from != f) return null // ambiguous
            from = f
        }
        if (from < 0) return null
        return squareName(from) + squareName(to) + (if (promotion != 0) roleChar(promotion).toString() else "")
    }

    /** Static exchange evaluation of a legal move, in pawns. */
    fun see(move: String): Int {
        val legal = legalMoves().firstOrNull { it.uci == move } ?: throw LunaError("illegal_move", "SEE requires a legal move")
        return See.see(pieces(), legal)
    }

    fun see(move: Move): Int = see(move.uci)

    private val statusCache: Status by lazy {
        val check = state.isCheck()
        val noMoves = rawMoves.isEmpty()
        Status(
            check = check,
            checkmate = check && noMoves,
            stalemate = !check && noMoves,
            insufficientMaterial = state.isInsufficientMaterial(),
            fiftyMoveRule = state.halfmoves >= 100,
        )
    }

    fun status(): Status = statusCache

    /** 64 cells from a8 to h1 (rank 8 first), null for empty squares. */
    fun board(): List<Piece?> = List(64) { index ->
        val p = state.board[(7 - index / 8) * 8 + index % 8]
        if (p == 0) null else Piece(roleChar(roleOf(p)).toString(), colorFor(p))
    }

    /** Pieces in square-index order (a1, b1, ..., h8). */
    fun pieces(): List<LocatedPiece> = (0 until 64).mapNotNull { sq ->
        val p = state.board[sq]
        if (p == 0) null else LocatedPiece(squareName(sq), roleChar(roleOf(p)).toString(), colorFor(p))
    }

    /** Pieces of [color] that attack [square] (chessops `kingAttackers` with the current occupancy), index order. */
    fun attackers(square: String, color: Color): List<String> {
        val sq = ChessState.parseSquare(square)
        require(sq >= 0) { "Invalid square $square" }
        val mask = state.attackersTo(sq, if (color == Color.WHITE) WHITE else ChessState.BLACK_COLOR, state.occupied())
        return (0 until 64).filter { mask and (1L shl it) != 0L }.map { squareName(it) }
    }

    fun defenders(square: String): List<String> {
        val sq = ChessState.parseSquare(square)
        require(sq >= 0) { "Invalid square $square" }
        val p = state.board[sq]
        return if (p == 0) emptyList() else attackers(square, colorFor(p))
    }

    fun material(): Material {
        val counts = mapOf(Color.WHITE to linkedMapOf("p" to 0, "n" to 0, "b" to 0, "r" to 0, "q" to 0, "k" to 0),
            Color.BLACK to linkedMapOf("p" to 0, "n" to 0, "b" to 0, "r" to 0, "q" to 0, "k" to 0))
        var white = 0
        var black = 0
        for (piece in pieces()) {
            val forColor = counts.getValue(piece.color)
            forColor[piece.type] = forColor.getValue(piece.type) + 1
            val value = Constants.PIECE_VALUES.getValue(piece.type)
            if (piece.color == Color.WHITE) white += value else black += value
        }
        return Material(white, black, white - black, counts)
    }

    fun view(): PositionView {
        val cells = board()
        val material = material()
        val status = status()
        return PositionView(
            fen = fen(),
            turn = turn,
            moveNumber = state.fullmoves,
            board = List(8) { rank ->
                cells.subList(rank * 8, rank * 8 + 8).joinToString("") { piece ->
                    when {
                        piece == null -> "."
                        piece.color == Color.WHITE -> piece.type.uppercase()
                        else -> piece.type
                    }
                }
            },
            pieces = pieces().map { ViewPiece(it.square, it.type, it.color) },
            legalMoves = legalMoves(),
            status = ViewStatus(status.check, status.checkmate, status.stalemate, status.insufficientMaterial, status.fiftyMoveRule),
            material = ViewMaterial(material.white, material.black, material.balance),
        )
    }

    override fun equals(other: Any?): Boolean = other is Position && other.fen() == fen()
    override fun hashCode(): Int = fen().hashCode()
    override fun toString(): String = "Position(${fen()})"

    private fun colorFor(p: Int): Color = if (colorOf(p) == WHITE) Color.WHITE else Color.BLACK
}

/** Port of server/chess/material.ts. */
fun materialAlongPv(position: Position, pv: List<String>): List<Int> {
    var current = position
    return pv.map { move -> current = current.play(move); current.material().balance }
}
