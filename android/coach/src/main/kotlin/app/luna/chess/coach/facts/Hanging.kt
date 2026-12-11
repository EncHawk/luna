package app.luna.chess.coach.facts

import app.luna.chess.coach.Constants
import app.luna.chess.coach.chess.Position
import app.luna.chess.coach.chess.See
import app.luna.chess.coach.facts.FactCommon.data
import app.luna.chess.coach.facts.FactCommon.forTurn
import app.luna.chess.coach.facts.FactCommon.sideName

/** Port of server/facts/hanging.ts. */
fun hangingFacts(position: Position): List<Fact> {
    val board = position.pieces()
    return board.mapNotNull { p ->
        if (p.type == "k") return@mapNotNull null
        val gains = See.captureGains(board, p.square)
        val defenders = position.defenders(p.square)
        val seeGain = maxOf(0, gains.maxOfOrNull { it.gain } ?: 0)
        if (gains.isEmpty() || defenders.isNotEmpty() && seeGain <= 0) return@mapNotNull null
        val label = p.type.uppercase()
        Fact(
            type = "hanging", side = p.color, squares = listOf(p.square), pieces = listOf("$label${p.square}"),
            salience = minOf(100, 40 + 8 * Constants.PIECE_VALUES.getValue(p.type)),
            data = data("square" to p.square, "piece" to p.type, "attackers" to position.attackers(p.square, p.color.opposite),
                "defenders" to defenders, "seeGain" to seeGain),
            text = "${sideName(p.color)} $label on ${p.square} " +
                (if (defenders.isNotEmpty()) "loses $seeGain pawns by exchange" else "is attacked and undefended") + ".",
        )
    }
}

fun trappedFacts(position: Position): List<Fact> {
    val result = ArrayList<Fact>()
    val board = position.pieces()
    for (p in board) {
        if (p.type == "p" || p.type == "k" || See.captureGains(board, p.square).none { it.gain > 0 }) continue
        val turn = forTurn(position, p.color) ?: continue
        val escapes = turn.legalMoves().filter { it.from == p.square && turn.see(it) >= 0 }.map { it.to }
        if (escapes.isEmpty()) {
            result += Fact(
                type = "trapped", side = p.color, squares = listOf(p.square), pieces = listOf("${p.type.uppercase()}${p.square}"),
                salience = 55, data = data("square" to p.square, "piece" to p.type, "escapes" to escapes),
                text = "${sideName(p.color)} ${p.type.uppercase()} on ${p.square} has no material-safe escape.",
            )
        }
    }
    return result
}
