package app.luna.chess.coach.prep

import app.luna.chess.coach.chess.Color
import app.luna.chess.coach.chess.Move
import app.luna.chess.coach.chess.MoveFlag
import app.luna.chess.coach.chess.Position
import app.luna.chess.coach.facts.Evidence
import app.luna.chess.coach.facts.fullPieceNames
import kotlin.math.abs

/** Desktop `PrepInsight`. [source] says who found it: the board itself, the engine, or a plausibility heuristic. */
data class PrepInsight(val id: String, val kind: String, val fen: String, val text: String, val squares: List<String>, val source: String) {
    companion object {
        const val STRUCTURE = "structure"
        const val PLAN = "plan"
        const val BOARD = "board"
    }
}

/** Ports of server/facts/formations.ts, server/prep/insights.ts and server/chess/prep-mistake.ts: exact facts about the board, never promised plans. */
object PrepInsights {
    private fun side(c: Color) = if (c == Color.WHITE) "White" else "Black"
    /** [square] as [color] sees it. */
    private fun from(color: Color, square: String) = if (color == Color.WHITE) square else "${square[0]}${'9' - square[1]}"
    private fun pawns(p: Position, color: Color) = p.pieces().filter { it.color == color && it.type == "p" }.map { it.square }

    fun formations(position: Position): List<PrepInsight> {
        val out = ArrayList<PrepInsight>()
        for (color in Color.entries) {
            val own = pawns(position, color)
            val enemy = pawns(position, color.opposite)
            val label = side(color)
            fun sq(s: String) = from(color, s)
            fun has(vararg s: String) = s.all { sq(it) in own }
            fun opposing(vararg s: String) = s.all { sq(it) in enemy }
            fun file(f: Char) = own.any { it[0] == f }
            fun add(id: String, text: String, vararg squares: String) {
                out += PrepInsight("$id-${color.code}", PrepInsight.STRUCTURE, position.fen(), "$label has $text", squares.toList(), PrepInsight.BOARD)
            }
            val queenPawn = own.firstOrNull { it[0] == 'd' }
            if (queenPawn != null && !file('c') && !file('e')) add("iqp", "an isolated queen pawn on $queenPawn; no friendly pawns remain on adjacent files.", queenPawn)
            if (has("c4", "d4") && !file('b') && !file('e'))
                add("hanging", "a hanging-pawn formation on ${sq("c4")} and ${sq("d4")}; no friendly pawns remain on the neighbouring b/e files.", sq("c4"), sq("d4"))
            if (has("d4") && !file('c') && opposing("c6", "d5") && enemy.none { it[0] == 'e' })
                add("carlsbad", "a Carlsbad-type c/d pawn asymmetry. This is a board pattern, not an opening-history identification.", sq("d4"), sq("c6"), sq("d5"))
            if (has("c4", "e4") && opposing("d6") && !file('d'))
                add("maroczy", "a Maroczy-type bind formation with pawns on ${sq("c4")} and ${sq("e4")} opposite a pawn on ${sq("d6")}.", sq("c4"), sq("e4"), sq("d6"))
            if (has("a3", "b3", "d3", "e3") && !file('c') && opposing("c5"))
                add("hedgehog", "a hedgehog pawn shell. Activity and breaks still need engine verification.", sq("a3"), sq("b3"), sq("d3"), sq("e3"))
            if (has("d5", "e4") && opposing("d6", "e5")) add("kid-chain", "the closed King's Indian-type d/e pawn-chain pattern.", sq("d5"), sq("e4"), sq("d6"), sq("e5"))
            if (has("d4", "e5") && opposing("d5", "e6")) add("french-chain", "the French-type locked d/e pawn-chain pattern.", sq("d4"), sq("e5"), sq("d5"), sq("e6"))
        }
        return out
    }

    fun middlegame(position: Position): List<PrepInsight> {
        val out = ArrayList(formations(position))
        val pieces = position.pieces()
        val fen = position.fen()
        fun add(id: String, text: String, squares: List<String>, kind: String) { out += PrepInsight(id, kind, fen, text, squares, PrepInsight.BOARD) }
        for (color in Color.entries) {
            val own = pawns(position, color)
            val enemy = pawns(position, color.opposite)
            val forward = if (color == Color.WHITE) 1 else -1
            for (f in 'a'..'h') if (own.none { it[0] == f }) {
                val kind = if (enemy.any { it[0] == f }) "half-open (only opposing pawns remain)" else "open (no pawns of either colour)"
                add("file-${color.code}-$f", "${side(color)}: the $f-file is $kind.", emptyList(), PrepInsight.PLAN)
            }
            val outposts = ('c'..'f').flatMap { f -> (4..6).map { from(color, "$f$it") } }.filter { s ->
                pieces.none { it.square == s } && position.attackers(s, color).any { it in own } &&
                    enemy.none { abs(it[0] - s[0]) == 1 && (it[1] - s[1]) * forward > 0 }
            }
            for (s in outposts.take(2)) add("weak-square-${color.code}-$s",
                "${side(color)} has a pawn-supported outpost candidate on $s; current enemy pawns ahead on adjacent files cannot challenge it without changing files.", listOf(s), PrepInsight.PLAN)
        }
        if (pieces.none { it.type == "p" && it.square[0] in "de" }) add("open-centre", "Open centre: no pawns remain on the d/e files.", emptyList(), PrepInsight.STRUCTURE)
        val black = pawns(position, Color.BLACK)
        val locks = pawns(position, Color.WHITE).filter { it[0] in "de" && "${it[0]}${it[1] + 1}" in black }
        if (locks.isNotEmpty()) add("closed-centre", "Closed centre: opposing pawns lock at least one central file.", locks, PrepInsight.STRUCTURE)
        Evidence.computeFacts(position).filter { it.type in FACTS }.forEachIndexed { i, f ->
            add("fact-${f.type}-${f.side.code}-$i", fullPieceNames(f.text), f.squares, PrepInsight.PLAN)
        }
        for (move in position.legalMoves()) {
            if (move.captured != null || pieces.none { it.square == move.from && it.type == "p" }) continue
            val after = position.play(move.uci)
            val contact = pawns(after, position.turn.opposite).any { move.to in after.attackers(it, position.turn) }
            if (contact) add("pawn-contact-${move.uci}", "Legal pawn-contact candidate: the origin and destination are highlighted. Whether the break works requires the engine lines.",
                listOf(move.from, move.to), PrepInsight.PLAN)
        }
        return out
    }

    private val FACTS = setOf("pawn_structure", "activity", "king_safety", "development")

    /** The most natural-looking legal move outside [exclude]. A plausibility heuristic, not a claim about what people play. */
    fun natural(position: Position, exclude: Collection<String>): Move? {
        val types = position.pieces().associate { it.square to it.type }
        fun value(m: Move) = (if (m.captured != null) 8 else 0) + (if (MoveFlag.CHECK in m.flags) 6 else 0) +
            when (types[m.from]) { "n", "b" -> 4; "q" -> 3; "p" -> 2; else -> 0 } + (if (position.see(m) < 0) 5 else 0)
        // Legal moves come sorted by UCI, so equal values keep that order.
        return position.legalMoves().filter { it.uci !in exclude }.maxByOrNull(::value)
    }
}
