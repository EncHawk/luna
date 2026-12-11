package app.luna.chess.coach.facts

import app.luna.chess.coach.chess.Attacks
import app.luna.chess.coach.chess.Color
import app.luna.chess.coach.chess.Position
import app.luna.chess.coach.facts.FactCommon.data
import app.luna.chess.coach.facts.FactCommon.sideName
import kotlin.math.abs

/** Port of server/facts/king-safety.ts. */
fun kingSafetyFacts(position: Position): List<Fact> {
    val board = position.pieces()
    return listOf(Color.WHITE, Color.BLACK).map { side ->
        val king = board.first { it.color == side && it.type == "k" }
        val forward = if (side == Color.WHITE) 1 else -1
        val kx = Attacks.file(king.square)
        val ky = Attacks.rank(king.square)
        val front = listOf(-1, 0, 1).mapNotNull { Attacks.squareAt(kx + it, ky + forward) }
        val farFront = listOf(-1, 0, 1).mapNotNull { Attacks.squareAt(kx + it, ky + 2 * forward) }
        val zone = ArrayList<String>()
        for (x in 0 until 8) for (y in 0 until 8) {
            val sq = Attacks.squareAt(x, y)!!
            if (Attacks.distance(sq, king.square) == 1 || sq in farFront) zone += sq
        }
        val shield = board.filter { it.color == side && it.type == "p" && it.square in front }.map { it.square }
        val openFiles = ArrayList<Map<String, Any?>>()
        for (dx in listOf(-1, 0, 1)) {
            val x = kx + dx
            if (x < 0 || x > 7) continue
            val pawns = board.filter { it.type == "p" && Attacks.file(it.square) == x }
            if (pawns.none { it.color == side }) openFiles += data("file" to "abcdefgh"[x].toString(), "kind" to if (pawns.isNotEmpty()) "half_open" else "open")
        }
        val enemies = LinkedHashSet<String>().apply { for (sq in zone) addAll(Attacks.attackers(board, sq, side.opposite)) }.sorted()
        // Current geometry cannot prove castling history; this flag means castled king placement.
        val castled = king.square in listOf("c1", "g1", "c8", "g8") && ky == (if (side == Color.WHITE) 0 else 7)
        Fact(
            type = "king_safety", side = side, squares = listOf(king.square) + shield + enemies, pieces = listOf("K${king.square}"),
            salience = minOf(60, 20 + 10 * enemies.size),
            data = data("king" to king.square, "shield" to shield, "openFiles" to openFiles, "attackers" to enemies, "castled" to castled),
            text = "${sideName(side)} king on ${king.square} has ${shield.size} shield pawns and ${enemies.size} enemy attackers in its zone.",
        )
    }
}

/** Port of server/facts/structure.ts `phase`: "opening", "middlegame" or "endgame". */
fun phase(position: Position): String {
    val material = position.material()
    val total = material.white + material.black
    val queens = material.counts.getValue(Color.WHITE).getValue("q") + material.counts.getValue(Color.BLACK).getValue("q")
    if (total <= 26 || queens == 0 && total <= 36) return "endgame"
    return if (position.fullmoves <= 12) "opening" else "middlegame"
}

/** Port of server/facts/structure.ts `structureFacts`. */
fun structureFacts(position: Position): List<Fact> {
    val result = ArrayList<Fact>()
    val board = position.pieces()
    val noQueens = board.none { it.type == "q" }
    for (side in listOf(Color.WHITE, Color.BLACK)) {
        val pawns = board.filter { it.type == "p" && it.color == side }
        val enemy = board.filter { it.type == "p" && it.color != side }
        val forward = if (side == Color.WHITE) 1 else -1
        fun addPawn(type: String, squares: List<String>, count: Int? = null) {
            result += Fact(
                type = "pawn_structure", side = side, squares = squares, pieces = squares.map { "P$it" },
                salience = if ("passed" in type) 45 else 20,
                data = linkedMapOf<String, Any?>("type" to type, "squares" to squares).apply { if (count != null) put("count", count) },
                text = "${sideName(side)} ${type.replace("_", " ")}: ${if (type == "islands") count else squares.joinToString(", ")}.",
            )
        }
        val files = pawns.map { Attacks.file(it.square) }.distinct().sorted()
        if (files.isNotEmpty()) addPawn("islands", pawns.map { it.square }, files.filterIndexed { i, x -> i == 0 || x != files[i - 1] + 1 }.size)
        for (x in files) {
            val group = pawns.filter { Attacks.file(it.square) == x }
            if (group.size > 1) addPawn("doubled", group.map { it.square })
        }
        for (pawn in pawns) {
            val px = Attacks.file(pawn.square)
            if (pawns.none { abs(Attacks.file(it.square) - px) == 1 }) addPawn("isolated", listOf(pawn.square))
            val passed = enemy.none { abs(Attacks.file(it.square) - px) <= 1 && (Attacks.rank(it.square) - Attacks.rank(pawn.square)) * forward > 0 }
            if (!passed) continue
            addPawn("passed", listOf(pawn.square))
            if (position.defenders(pawn.square).any { sq -> pawns.any { it.square == sq } }) addPawn("protected_passed", listOf(pawn.square))
            if (noQueens && phase(position) == "endgame") {
                val promotion = Attacks.squareAt(px, if (side == Color.WHITE) 7 else 0)!!
                val kingSquare = { c: Color -> board.first { it.type == "k" && it.color == c }.square }
                val kingDistances = data("w" to Attacks.distance(kingSquare(Color.WHITE), promotion), "b" to Attacks.distance(kingSquare(Color.BLACK), promotion))
                val distance = abs(Attacks.rank(promotion) - Attacks.rank(pawn.square))
                result += Fact(
                    type = "passed_race", side = side, squares = listOf(pawn.square, promotion), pieces = listOf("P${pawn.square}"), salience = 50,
                    data = data("pawn" to pawn.square, "distance" to distance, "kingDistances" to kingDistances),
                    text = "${sideName(side)} pawn on ${pawn.square} is $distance ranks from promotion.",
                )
            }
        }
        for (p in board.filter { it.color == side }) {
            val kinds = ArrayList<String>()
            val x = Attacks.file(p.square)
            if (p.type == "r") {
                if (pawns.none { Attacks.file(it.square) == x }) kinds += if (enemy.any { Attacks.file(it.square) == x }) "semi_open_file" else "open_file"
                if (Attacks.rank(p.square) == (if (side == Color.WHITE) 6 else 1)) kinds += "seventh_rank"
            }
            val relativeRank = if (side == Color.WHITE) Attacks.rank(p.square) + 1 else 8 - Attacks.rank(p.square)
            if (p.type == "n" && relativeRank in 4..6 && position.defenders(p.square).any { sq -> pawns.any { it.square == sq } } &&
                enemy.none { abs(Attacks.file(it.square) - x) == 1 && (Attacks.rank(it.square) - Attacks.rank(p.square)) * forward > 0 }
            ) kinds += "outpost"
            for (kind in kinds) {
                result += Fact(
                    type = "activity", side = side, squares = listOf(p.square), pieces = listOf("${p.type.uppercase()}${p.square}"), salience = 25,
                    data = data("piece" to p.type, "square" to p.square, "kind" to kind),
                    text = "${sideName(side)} ${p.type.uppercase()} on ${p.square}: ${kind.replace("_", " ")}.",
                )
            }
        }
        if (position.fullmoves <= 12) {
            val backRank = if (side == Color.WHITE) 0 else 7
            val undeveloped = board.filter {
                it.color == side && (it.type == "n" && it.square[0] in "bg" || it.type == "b" && it.square[0] in "cf") && Attacks.rank(it.square) == backRank
            }.map { it.square }
            val centre = pawns.filter { it.square[0] in "de" }.map { it.square }
            result += Fact(
                type = "development", side = side, squares = undeveloped + centre,
                pieces = undeveloped.map { sq -> board.first { it.square == sq }.type.uppercase() + sq }, salience = 25,
                data = data("undeveloped" to undeveloped, "centre" to centre),
                text = "${sideName(side)} has ${undeveloped.size} minor pieces on starting squares.",
            )
        }
    }
    return result
}
