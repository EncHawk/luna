package app.luna.chess.coach.facts

import app.luna.chess.coach.chess.Color
import app.luna.chess.coach.chess.Position
import app.luna.chess.coach.json.JsonEncodable

/**
 * One engine-independent observation about a position (shared/types.ts Fact). [data] holds the type-specific
 * payload in the desktop's key order; its values are strings, numbers, booleans, lists, maps and [app.luna.chess.coach.chess.Move]s.
 */
data class Fact(
    val type: String,
    val side: Color,
    val squares: List<String>,
    val pieces: List<String>,
    val salience: Int,
    val data: Map<String, Any?>,
    val text: String,
    val id: String = "",
) : JsonEncodable {
    override fun toJson(): Map<String, Any?> = linkedMapOf(
        "type" to type, "side" to side.code, "squares" to squares, "pieces" to pieces, "salience" to salience,
        "data" to data, "text" to text, "id" to id,
    )
}

/** Thrown where the desktop throws a plain `Error` (bad evidence or classification inputs). */
class CoachException(message: String) : RuntimeException(message)

/** Port of server/facts/common.ts. */
internal object FactCommon {
    fun sideName(side: Color): String = if (side == Color.WHITE) "White" else "Black"

    /** [position] with [side] to move (en passant cleared), or null when that position is illegal. */
    fun forTurn(position: Position, side: Color): Position? {
        if (position.turn == side) return position
        val fields = position.fen().split(" ").toMutableList()
        fields[1] = side.code
        fields[3] = "-"
        return try {
            Position.fromStrictFen(fields.joinToString(" "))
        } catch (e: RuntimeException) {
            null
        }
    }

    fun pieceLabels(position: Position, squares: List<String>): List<String> {
        val pieces = position.pieces()
        return squares.mapNotNull { sq -> pieces.firstOrNull { it.square == sq }?.let { "${it.type.uppercase()}$sq" } }
    }

    fun data(vararg pairs: Pair<String, Any?>): Map<String, Any?> = linkedMapOf(*pairs)
}

/** `renderPieceList`: piece labels such as `Ke1` per colour, in board order. */
fun renderPieceList(position: Position): Map<Color, List<String>> {
    val result = linkedMapOf<Color, MutableList<String>>(Color.WHITE to mutableListOf(), Color.BLACK to mutableListOf())
    for (p in position.pieces()) result.getValue(p.color).add("${p.type.uppercase()}${p.square}")
    return result
}

private val PIECE_NAMES = mapOf("P" to "pawn", "N" to "knight", "B" to "bishop", "R" to "rook", "Q" to "queen", "K" to "king")
private val PIECE_LETTER_ON = Regex("""\b([PNBRQK]) on\b""")

/** Port of `fullPieceNames` (server/facts/narration.ts): "N on f3" becomes "knight on f3". */
fun fullPieceNames(text: String): String = PIECE_LETTER_ON.replace(text) { "${PIECE_NAMES.getValue(it.groupValues[1])} on" }
