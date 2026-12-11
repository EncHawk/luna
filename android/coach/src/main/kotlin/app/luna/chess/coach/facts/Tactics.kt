package app.luna.chess.coach.facts

import app.luna.chess.coach.Constants
import app.luna.chess.coach.analysis.Probes
import app.luna.chess.coach.chess.Attacks
import app.luna.chess.coach.chess.Color
import app.luna.chess.coach.chess.Move
import app.luna.chess.coach.chess.MoveFlag
import app.luna.chess.coach.chess.Position
import app.luna.chess.coach.chess.See
import app.luna.chess.coach.chess.SeeMove
import app.luna.chess.coach.facts.FactCommon.data
import app.luna.chess.coach.facts.FactCommon.forTurn
import app.luna.chess.coach.facts.FactCommon.pieceLabels
import app.luna.chess.coach.facts.FactCommon.sideName

/** Port of server/facts/tactics.ts and threats.ts. */
private fun worth(type: String): Int = if (type == "k") 1000 else Constants.PIECE_VALUES.getValue(type)

private val SLIDERS = setOf("b", "r", "q")
private val DIRECTIONS = listOf(1 to 0, -1 to 0, 0 to 1, 0 to -1, 1 to 1, 1 to -1, -1 to 1, -1 to -1)

/** Pins and skewers along every slider's rays. */
fun lineFacts(position: Position): List<Fact> {
    val pieces = position.pieces()
    val bySquare = pieces.associateBy { it.square }
    val result = ArrayList<Fact>()
    for (p in pieces.filter { it.type in SLIDERS }) {
        for ((dx, dy) in DIRECTIONS) {
            if (p.type == "b" && (dx == 0 || dy == 0) || p.type == "r" && dx != 0 && dy != 0) continue
            val occupied = ArrayList<app.luna.chess.coach.chess.LocatedPiece>(2)
            for (n in 1 until 8) {
                val sq = Attacks.squareAt(Attacks.file(p.square) + dx * n, Attacks.rank(p.square) + dy * n) ?: break
                bySquare[sq]?.let { occupied += it }
                if (occupied.size == 2) break
            }
            if (occupied.size < 2) continue
            val (front, back) = occupied
            if (front.color == p.color || back.color == p.color) continue
            val squares = listOf(p.square, front.square, back.square)
            val labels = pieceLabels(position, squares)
            val pt = p.type.uppercase(); val ft = front.type.uppercase(); val bt = back.type.uppercase()
            if (worth(back.type) > worth(front.type)) {
                result += Fact(
                    type = "pin", side = p.color, squares = squares, pieces = labels, salience = if (back.type == "k") 55 else 35,
                    data = data("pinner" to p.square, "pinned" to front.square, "target" to back.square, "absolute" to (back.type == "k")),
                    text = "${sideName(p.color)} $pt on ${p.square} pins $ft on ${front.square} to $bt on ${back.square}.",
                )
            }
            if (back.type != "k" && (worth(front.type) > worth(back.type) || front.type != "p" && position.defenders(back.square).isEmpty())) {
                result += Fact(
                    type = "skewer", side = p.color, squares = squares, pieces = labels, salience = 50,
                    data = data("attacker" to p.square, "front" to front.square, "back" to back.square),
                    text = "${sideName(p.color)} $pt on ${p.square} skewers $ft on ${front.square} and $bt on ${back.square}.",
                )
            }
        }
    }
    return result
}

/** Attacks that [move] uncovers for a friendly slider standing still. */
fun discoveredByMove(position: Position, move: Move): List<Fact> {
    val after = position.play(move.uci)
    val beforePieces = position.pieces()
    val board = after.pieces()
    val result = ArrayList<Fact>()
    val sliders = board.filter { p ->
        p.color == position.turn && p.type in SLIDERS && p.square != move.to && p.square != move.from &&
            beforePieces.any { it.square == p.square && it.type == p.type }
    }
    for (slider in sliders) {
        for (target in board.filter { it.color != position.turn }) {
            if (!Attacks.attacks(board, slider.square, target.square) || Attacks.attacks(beforePieces, slider.square, target.square)) continue
            result += Fact(
                type = "discovered", side = position.turn, squares = listOf(move.from, move.to, slider.square, target.square),
                pieces = pieceLabels(after, listOf(slider.square, target.square)), salience = 60,
                data = data("move" to move, "mover" to move.from, "slider" to slider.square, "target" to target.square, "isCheck" to (target.type == "k")),
                text = "${move.san} opens ${slider.type.uppercase()} on ${slider.square} against ${target.type.uppercase()} on ${target.square}.",
            )
        }
    }
    return result
}

/** Forks, discovered attacks and mates in one available to either side. */
fun moveTactics(position: Position): List<Fact> {
    val result = ArrayList<Fact>()
    for (side in listOf(Color.WHITE, Color.BLACK)) {
        val turn = forTurn(position, side) ?: continue
        for (move in turn.legalMoves()) {
            val after = turn.play(move.uci)
            val board = after.pieces()
            val forker = board.first { it.square == move.to }
            if (MoveFlag.CASTLE !in move.flags && See.captureGains(board, move.to).none { it.gain > 0 }) {
                val targets = board.filter { p ->
                    p.color != side && Attacks.attacks(board, move.to, p.square) &&
                        (p.type == "k" || worth(p.type) > worth(forker.type) || after.defenders(p.square).isEmpty()) &&
                        (p.type == "k" || Attacks.kingSafe(See.afterMove(board, SeeMove(move.to, p.square, listOf(MoveFlag.CAPTURE))), side))
                }.map { it.square }
                if (targets.size >= 2) {
                    result += Fact(
                        type = "fork", side = side, squares = listOf(move.from, move.to) + targets,
                        pieces = pieceLabels(after, listOf(move.to) + targets), salience = 70,
                        data = data("move" to move, "forker" to move.to, "targets" to targets),
                        text = "${move.san} forks ${targets.joinToString(" and ")}.",
                    )
                }
            }
            result += discoveredByMove(turn, move)
            if (side == position.turn && MoveFlag.MATE in move.flags) {
                result += Fact(
                    type = "mate_threat", side = side, squares = listOf(move.from, move.to), pieces = pieceLabels(turn, listOf(move.from)),
                    salience = 100, data = data("move" to move, "mateIn" to 1, "source" to "legal"),
                    text = "${sideName(side)} can play ${move.san}, mate in one.",
                )
            }
        }
    }
    return result
}

/** Mate-in-one threats found by the null-move probes. */
fun threatFacts(probes: Probes?): List<Fact> {
    if (probes == null) return emptyList()
    return listOf(probes.threatBefore, probes.threatAfter).mapNotNull { probe ->
        val move = probe.threatMove
        if (!probe.real || probe.fen.isNullOrEmpty() || move == null || MoveFlag.MATE !in move.flags) return@mapNotNull null
        Fact(
            type = "mate_threat", side = Position.fromStrictFen(probe.fen).turn, squares = listOf(move.from, move.to), pieces = emptyList(),
            salience = 100, data = data("move" to move, "mateIn" to 1, "source" to probe.kind),
            text = "${move.san} is a mate-in-one threat after passing the turn.",
        )
    }
}
