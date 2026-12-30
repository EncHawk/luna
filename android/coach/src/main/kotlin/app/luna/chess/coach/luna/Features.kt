package app.luna.chess.coach.luna

import app.luna.chess.coach.chess.Color
import app.luna.chess.coach.facts.EvidencePacket
import app.luna.chess.coach.facts.Fact
import app.luna.chess.coach.facts.fullPieceNames
import app.luna.chess.coach.json.JsJson

/*
 * Port of server/insights/features.ts: one position's evidence rendered as the exact prompt Luna was
 * fine-tuned on. The text must stay byte for byte the desktop's (LunaParityTest compares them).
 */

/** Scores are from White's point of view, as everywhere else in the app. */
data class InsightScore(val cp: Int?, val mate: Int?, val winPct: Double)

/** [fen]: where the line starts when it is not the brief's own position (lines Luna got from the analyse tool). */
data class InsightLine(
    val san: String,
    val uci: String,
    val pvSan: List<String>,
    val pvUci: List<String>,
    val score: InsightScore,
    val fen: String? = null,
)

/** Human-move data. The phone has no Maia, so it is always null there; kept so the port stays complete. */
data class HumanMove(val uci: String, val san: String, val prob: Double)
data class HumanData(val moves: List<HumanMove>, val flags: List<String>)

data class LastMove(val fenBefore: String, val uci: String, val san: String)
data class BoardNote(val side: Color, val type: String, val text: String, val squares: List<String>)
data class ThreatNote(val fen: String, val side: Color, val san: String, val pvSan: List<String>, val pvUci: List<String>, val swingPct: Double)

data class InsightFeatures(
    val phase: String,
    val fen: String,
    val turn: Color,
    val fullmove: Int,
    val rating: Int,
    val depth: Int,
    val engine: String,
    val lastMove: LastMove?,
    val eval: InsightScore,
    val lines: List<InsightLine>,
    val human: HumanData?,
    val facts: List<BoardNote>,
    val threat: ThreatNote?,
)

object Features {
    const val PROMPT_VERSION = "insights.v1"
    /** Luna was trained on 8-ply lines. */
    const val PLIES = 8

    private fun round1(value: Double): Double = Math.round(value * 10) / 10.0

    fun fromPacket(packet: EvidencePacket, human: HumanData?, rating: Int, plies: Int = PLIES): InsightFeatures {
        val eval = packet.eval
        require(eval != null && packet.lines.isNotEmpty()) { "No engine lines for this position" }
        val fields = packet.position.fen.split(" ")
        val turn = Color.of(fields[1])
        val threat = packet.threats.threatBefore
        val threatMove = threat.threatMove
        val threatFen = threat.fen
        return InsightFeatures(
            phase = packet.position.phase, fen = packet.position.fen, turn = turn, fullmove = fields[5].toInt(), rating = rating,
            depth = packet.meta.depth, engine = packet.meta.engine,
            lastMove = packet.lastMove?.let { LastMove(it.fenBefore, it.move.uci, it.move.san) },
            eval = InsightScore(eval.cp, eval.mate, eval.winPct),
            lines = packet.lines.map {
                InsightLine(it.move.san, it.move.uci, it.pvSan.take(plies), it.pvUci.take(plies), InsightScore(it.score.cp, it.score.mate, it.score.winPct))
            },
            human = human?.let { h -> h.copy(moves = h.moves.map { it.copy(prob = round1(it.prob)) }) },
            facts = curateFacts(packet, human),
            threat = if (threat.real && threatMove != null && !threatFen.isNullOrEmpty() && !threat.pvSan.isNullOrEmpty()) {
                ThreatNote(threatFen, turn.opposite, threatMove.san, threat.pvSan.take(plies), threat.pvUci.orEmpty().take(plies), round1(threat.swingPct ?: 0.0))
            } else null,
        )
    }

    private val LEADING_SAN = Regex("""^(O-O-O|O-O|[KQRBN]?[a-h]?[1-8]?x?[a-h][1-8](?:=[QRBN])?[+#]?)\s""")
    private val CHECK_MARK = Regex("[+#]$")
    private val DULL_MATERIAL = Regex("balance is (?:-|0 pawns)")
    private val NO_ATTACKERS = Regex("""\b0 enemy attackers\b""")
    private val NO_SHIELD = Regex("""\b0 shield pawns\b""")

    /**
     * Keeps notes a coach would use. Move-specific notes survive only when their move is in the engine lines or a
     * likely human move, so the prose never praises a move the lines don't back.
     */
    fun curateFacts(packet: EvidencePacket, human: HumanData?): List<BoardNote> {
        val relevant = (packet.lines.flatMap { it.pvSan } + human?.moves.orEmpty().filter { it.prob >= 3 }.map { it.san })
            .map { CHECK_MARK.replace(it, "") }.toSet()
        val kept = ArrayList<BoardNote>()
        val all: List<Fact> = packet.facts[Color.WHITE].orEmpty() + packet.facts[Color.BLACK].orEmpty()
        for (f in all.sortedWith { a, b -> if (a.salience != b.salience) b.salience - a.salience else JsJson.localeCompare(a.id, b.id) }) {
            var text = f.text
            val san = LEADING_SAN.find(text)?.groupValues?.get(1)
            if (f.type == "only_move") {
                if (san == null) continue
                text = "$san is the only good move; the alternatives are much worse."
            } else if (san != null && CHECK_MARK.replace(san, "") !in relevant) continue
            if (f.type == "material" && DULL_MATERIAL.containsMatchIn(text)) continue
            // One discovered-attack note per idea: many moves of the same piece open the same line.
            val idea = if (f.type == "discovered" && san != null) text.substring(san.length) else null
            if (!idea.isNullOrEmpty() && kept.any { it.type == "discovered" && it.text.endsWith(fullPieceNames(idea)) }) continue
            if (f.type == "pawn_structure" && "islands" in text) continue
            if (f.type == "king_safety" && NO_ATTACKERS.containsMatchIn(text) && !NO_SHIELD.containsMatchIn(text)) continue
            if (kept.any { it.text == text }) continue
            kept += BoardNote(f.side, f.type, fullPieceNames(text), f.squares)
        }
        return kept.take(8)
    }

    fun sideName(side: Color): String = if (side == Color.WHITE) "White" else "Black"

    /** Coarse wording only: exact percentages never reach the prompt. Thresholds match the checker. */
    fun assessment(score: InsightScore): String {
        if (score.mate != null && score.mate != 0) return "${if (score.mate > 0) "White" else "Black"} has a forced mate in ${Math.abs(score.mate)}"
        val leader = if (score.winPct >= 50) "White" else "Black"
        val edge = maxOf(score.winPct, 100 - score.winPct)
        return when {
            edge >= 90 -> "$leader is winning"
            edge >= 75 -> "$leader is clearly better"
            edge >= 60 -> "$leader is slightly better"
            else -> "the position is roughly equal"
        }
    }

    /** SAN moves with Lichess numbering: "4... Nf6 5. Nxd4 e6". */
    fun numbered(sans: List<String>, turn: Color, fullmove: Int): String {
        var n = fullmove
        var side = turn
        return sans.mapIndexed { i, san ->
            val text = if (side == Color.WHITE) "$n. $san" else if (i == 0) "$n... $san" else san
            if (side == Color.BLACK) n++
            side = side.opposite
            text
        }.joinToString(" ")
    }

    /** The user half of the trained prompt: the notes on the position. */
    fun renderBrief(f: InsightFeatures): String {
        val best = f.lines.first()
        val lines = ArrayList<String>()
        lines += "Phase: ${f.phase}"
        lines += "Side to move: ${sideName(f.turn)}"
        lines += "Player rating: about ${f.rating}"
        f.lastMove?.let { lines += "Previous move: ${sideName(f.turn.opposite)} played ${it.san}" }
        lines += "Assessment: ${assessment(f.eval)}"
        lines += "Main line: ${numbered(best.pvSan, f.turn, f.fullmove)}"
        f.lines.drop(1).forEach { lines += "Alternative: ${it.san} (${assessment(it.score)})" }
        // Without a human-move model the section is left out, not guessed.
        f.human?.let { human ->
            val top = human.moves.filter { it.prob >= 3 }.take(4)
            lines += "What players rated about ${f.rating} choose here: " +
                top.joinToString(", ") { "${it.san} (${Math.round(it.prob)}%)" }.ifEmpty { "no clear favourite" }
            if ("hard_to_find" in human.flags) lines += "Note: ${best.san} is hard to find for players at this rating."
            if ("popular_mistake" in human.flags) lines += "Note: the most popular move at this rating, ${human.moves.first().san}, is a mistake."
        }
        f.threat?.let {
            val side = sideName(it.side)
            lines += "Threat to watch: if it were $side's move, $side would play ${it.san} (line: ${it.pvSan.joinToString(" ")})."
        }
        if (f.facts.isNotEmpty()) {
            lines += "Board notes:"
            f.facts.forEach { lines += "- ${it.text}" }
        }
        return lines.joinToString("\n")
    }

    fun renderInsightPrompt(f: InsightFeatures): List<ChatMessage> = listOf(
        ChatMessage("system", "$PROMPT_VERSION\n${Prompts.INSIGHTS}"),
        ChatMessage("user", renderBrief(f)),
    )
}
