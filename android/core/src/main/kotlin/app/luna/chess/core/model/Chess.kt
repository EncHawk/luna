package app.luna.chess.core.model

import kotlin.math.abs
import kotlin.math.exp

enum class Side(val fenChar: Char, val label: String) {
    WHITE('w', "White"),
    BLACK('b', "Black");

    val opposite: Side get() = if (this == WHITE) BLACK else WHITE
}

enum class PieceType(val letter: Char, val value: Int) {
    PAWN('p', 1), KNIGHT('n', 3), BISHOP('b', 3), ROOK('r', 5), QUEEN('q', 9), KING('k', 0);

    companion object {
        fun fromLetter(c: Char): PieceType? = entries.firstOrNull { it.letter == c.lowercaseChar() }
    }
}

data class Piece(val side: Side, val type: PieceType) {
    val fenChar: Char get() = if (side == Side.WHITE) type.letter.uppercaseChar() else type.letter

    companion object {
        fun fromFenChar(c: Char): Piece? {
            val type = PieceType.fromLetter(c) ?: return null
            return Piece(if (c.isUpperCase()) Side.WHITE else Side.BLACK, type)
        }
    }
}

/** Squares are 0..63 with 0 = a1, 7 = h1, 56 = a8, 63 = h8. */
object Squares {
    fun file(sq: Int): Int = sq % 8
    fun rank(sq: Int): Int = sq / 8
    fun of(file: Int, rank: Int): Int = rank * 8 + file
    fun name(sq: Int): String = "${'a' + file(sq)}${rank(sq) + 1}"
    fun parse(name: String): Int? {
        if (name.length != 2) return null
        val f = name[0] - 'a'
        val r = name[1] - '1'
        return if (f in 0..7 && r in 0..7) of(f, r) else null
    }
}

data class Move(
    val uci: String,
    val san: String,
    val from: Int,
    val to: Int,
    val promotion: PieceType? = null,
    val capture: Boolean = false,
    val check: Boolean = false,
    val mate: Boolean = false,
    val castle: Boolean = false,
    /** The piece type taken by this move (a pawn for en passant), or null. */
    val captured: PieceType? = null,
)

/** Win/draw/loss expectation in per mille from White's point of view (Stockfish `UCI_ShowWDL`). */
data class Wdl(val win: Int, val draw: Int, val loss: Int)

/** Engine score from White's point of view. [wdl] is set when the engine reports it; [wonBy] after checkmate. */
data class Score(val cp: Int?, val mate: Int?, val wdl: Wdl? = null, val wonBy: Side? = null) {
    /** White's expected score in percent (0..100), the same logistic curve the web app uses. */
    val winPct: Double
        get() = when {
            wonBy != null -> if (wonBy == Side.WHITE) 100.0 else 0.0
            mate != null -> if (mate > 0) 100.0 else 0.0
            else -> 50 + 50 * (2 / (1 + exp(-0.00368208 * (cp ?: 0))) - 1)
        }

    val label: String
        get() = when {
            wonBy != null -> if (wonBy == Side.WHITE) "1-0" else "0-1"
            mate != null -> "${if (mate < 0) "−" else ""}M${abs(mate)}"
            else -> {
                val v = (cp ?: 0) / 100.0
                "${if (v > 0) "+" else ""}${String.format(java.util.Locale.ROOT, "%.2f", v)}"
            }
        }

    companion object {
        fun cp(value: Int) = Score(value, null)
        fun mate(moves: Int) = Score(null, moves)
    }
}

data class Line(
    val rank: Int,
    val move: Move,
    val score: Score,
    val depth: Int,
    val pvSan: List<String>,
    val pvUci: List<String>,
)

enum class GameStatus { ONGOING, CHECKMATE, STALEMATE, INSUFFICIENT_MATERIAL, FIFTY_MOVE }

data class Material(val white: Int, val black: Int)

/** Everything a screen needs to draw a position. The rules provider is the only source of these facts. */
data class PositionView(
    val fen: String,
    val board: List<Piece?>,
    val turn: Side,
    val legalMoves: List<Move>,
    val inCheck: Boolean,
    val status: GameStatus,
    val material: Material,
    val lastMove: Move? = null,
) {
    /** Board as 8 FEN rank strings, rank 8 first (the desktop `PositionView.board` shape). */
    val ranks: List<String>
        get() = fen.substringBefore(' ').split('/')

    val kingInCheckSquare: Int?
        get() = if (!inCheck) null else board.indexOfFirst { it == Piece(turn, PieceType.KING) }.takeIf { it >= 0 }

    val statusLabel: String
        get() = when (status) {
            GameStatus.CHECKMATE -> "Checkmate"
            GameStatus.STALEMATE -> "Stalemate"
            GameStatus.INSUFFICIENT_MATERIAL -> "Insufficient material"
            GameStatus.FIFTY_MOVE -> "Fifty-move rule"
            GameStatus.ONGOING -> "${turn.label} to move${if (inCheck) " · Check" else ""}"
        }
}

data class Opening(val eco: String, val name: String)

enum class Level(val label: String) { BEGINNER("Beginner"), INTERMEDIATE("Intermediate"), ADVANCED("Advanced") }

enum class Classification(val label: String, val glyph: String) {
    BEST("best", ""), GOOD("good", ""), INACCURACY("inaccuracy", "?!"),
    MISTAKE("mistake", "?"), BLUNDER("blunder", "??"), ONLY_MOVE("only move", "!");

    val isError: Boolean get() = this == INACCURACY || this == MISTAKE || this == BLUNDER
}

enum class Phase { OPENING, MIDDLEGAME, ENDGAME }

enum class ThemeTag(val label: String) {
    IGNORED_THREAT("ignored threat"), HUNG_PIECE("hung piece"), MISSED_TACTIC("missed tactic"),
    MISSED_MATE("missed mate"), ALLOWED_TACTIC("allowed tactic"), KING_EXPOSED("king exposed"),
    ENDGAME_TECHNIQUE("endgame technique"), POSITIONAL("positional"),
}

/** Move-quality annotations (PGN NAGs 1..6). */
enum class Nag(val code: Int, val glyph: String, val label: String) {
    GOOD(1, "!", "Good move"), MISTAKE(2, "?", "Mistake"), BRILLIANT(3, "!!", "Brilliant move"),
    BLUNDER(4, "??", "Blunder"), INTERESTING(5, "!?", "Interesting move"), DUBIOUS(6, "?!", "Dubious move"),
}
