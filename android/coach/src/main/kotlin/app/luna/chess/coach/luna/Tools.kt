package app.luna.chess.coach.luna

import app.luna.chess.coach.chess.Color
import app.luna.chess.coach.chess.Move
import app.luna.chess.coach.chess.Position

data class IllegalMove(val move: String, val reason: String)
data class PlayedStep(val san: String, val uci: String, val fenBefore: String)
data class PlayRequest(val played: List<PlayedStep>, val fen: String, val notLegal: IllegalMove? = null)

/** What a tool call reached: the moves played from the root, and the position's own features. */
data class ToolReach(val played: List<PlayedStep>, val features: InsightFeatures)

/** Port of server/insights/tools.ts and questions.ts: the engine as a tool. Luna names moves, the app plays them. */
object LunaToolbox {
    const val ANALYSE = "analyse"

    /** The OpenAI-style tool declaration sent to llama-server. */
    val DECLARATION: Map<String, Any?> by lazy {
        linkedMapOf(
            "type" to "function",
            "function" to linkedMapOf(
                "name" to ANALYSE, "description" to Prompts.ANALYSE_TOOL,
                "parameters" to linkedMapOf(
                    "type" to "object",
                    "properties" to linkedMapOf(
                        "moves" to linkedMapOf(
                            "type" to "array", "items" to linkedMapOf("type" to "string"),
                            "description" to "SAN moves to play first, in order, e.g. [\"Bc4\", \"Nf6\"]",
                        ),
                    ),
                    "required" to listOf("moves"),
                ),
            ),
        )
    }

    fun chatPrompt(f: InsightFeatures) = ChatMessage("system", Prompts.coachChat(Features.renderBrief(f)))

    fun turnOf(fen: String): String = if (fen.split(" ").getOrNull(1) == "b") "black" else "white"

    /** SAN moves from a position, numbered the way Lichess writes them. */
    fun movesFrom(fen: String, sans: List<String>): String {
        val fields = fen.split(" ")
        return Features.numbered(sans, Color.of(fields[1]), fields.getOrNull(5)?.toIntOrNull()?.takeIf { it != 0 } ?: 1)
    }

    private val PIECE = mapOf('K' to "king", 'Q' to "queen", 'R' to "rook", 'B' to "bishop", 'N' to "knight")
    private val CASTLING = Regex("^O-O(-O)?$")
    private val TARGET = Regex("([a-h][1-8])(?:=[QRBN])?$")
    private val TURN_FIELD = Regex(" [wb] ")
    private val EP_FIELD = Regex(" [a-h][36] ")

    private fun norm(san: String) = InsightCheck.strip(san.trim()).replace('0', 'O')

    /** A SAN the player or Luna wrote, matched leniently: a missing or extra "x" or check sign still counts. */
    fun findMove(p: Position, san: String): Move? {
        val want = norm(san)
        val legal = p.legalMoves()
        legal.firstOrNull { norm(it.san) == want }?.let { return it }
        fun loose(s: String) = norm(s).replace("x", "")
        return legal.filter { loose(it.san) == loose(want) }.singleOrNull()
    }

    /** Why a move cannot be played, in words a coach can repeat. Computed from the board, never guessed. */
    fun illegalReason(p: Position, san: String): String {
        val turn = Features.sideName(p.turn)
        val other = Features.sideName(p.turn.opposite)
        val want = norm(san)
        if (CASTLING.containsMatchIn(want)) return "$turn cannot castle that way here."
        val piece = PIECE[want.firstOrNull()] ?: "pawn"
        val to = TARGET.find(want)?.groupValues?.get(1) ?: return "$san is not a move."
        val theirs = try {
            val flipped = EP_FIELD.replaceFirst(TURN_FIELD.replaceFirst(p.fen(), " ${p.turn.opposite.code} "), " - ")
            findMove(Position.fromStrictFen(flipped), san) != null
        } catch (_: RuntimeException) {
            false // With the other side to move the position may be illegal (a king in check): no hint then.
        }
        if (theirs) return "It is $turn's move, and $san is a $other move."
        return "$turn has no $piece that can move to $to in this position."
    }

    /** Plays the requested moves from the root while they are legal; the rest is reported, never guessed. */
    fun playRequest(rootFen: String, moves: Any?): PlayRequest {
        val asked = (moves as? List<*>).orEmpty().map { it.toString() }.filter { it.isNotBlank() }
        var p = Position.fromStrictFen(rootFen)
        val played = ArrayList<PlayedStep>()
        for (san in asked) {
            val move = findMove(p, san) ?: return PlayRequest(played, p.fen(), IllegalMove(san, illegalReason(p, san)))
            played += PlayedStep(move.san, move.uci, p.fen())
            p = p.play(move.uci)
        }
        return PlayRequest(played, p.fen())
    }

    /** The tool's answer for a position reached from the current one, in the desktop's key order. */
    fun analysisResult(rootFen: String, played: List<String>, f: InsightFeatures, notes: List<String>, notLegal: IllegalMove?): Map<String, Any?> =
        linkedMapOf<String, Any?>(
            "turn" to turnOf(f.fen),
            "played" to if (played.isEmpty()) "(none: this is the current position)" else movesFrom(rootFen, played),
        ).apply {
            if (notLegal != null) put("notLegal", linkedMapOf("move" to notLegal.move, "reason" to notLegal.reason))
            put("assessment", Features.assessment(f.eval))
            put("lines", f.lines.map { linkedMapOf("moves" to movesFrom(f.fen, it.pvSan), "assessment" to Features.assessment(it.score)) })
            if (notes.isNotEmpty()) put("notes", notes)
        }

    /** The board notes of a reached position, plus the threat there. */
    fun notes(f: InsightFeatures): List<String> = f.facts.take(5).map { it.text } +
        listOfNotNull(f.threat?.let { "If it were their move, ${Features.sideName(it.side)} would play ${movesFrom(it.fen, it.pvSan)}" })

    /** Lines the checker and the move links may use after tool calls. */
    fun reachedLines(rootFen: String, reaches: List<ToolReach>): List<InsightLine> = reaches.flatMap { (played, f) ->
        val own = f.lines.map { it.copy(fen = f.fen) }
        val best = f.lines.firstOrNull()
        val joined = if (played.isNotEmpty() && best != null) {
            listOf(best.copy(fen = rootFen, san = played[0].san, uci = played[0].uci, pvSan = played.map { it.san } + best.pvSan, pvUci = played.map { it.uci } + best.pvUci))
        } else emptyList()
        joined + own
    }

    // Uppercase pieces only: a lowercase "bc4" is ambiguous, and bare squares need move context.
    private val TOKEN = Regex("""(?<![\w-])(?:O-O-O|O-O|[KQRBN][a-h]?[1-8]?x?[a-h][1-8]|[a-h]x[a-h][1-8](?:=[QRBN])?|[a-h][1-8](?:=[QRBN])?)[+#!?]*(?![\w-])""")
    private val LOCATION = Regex("""\b(?:on|at|from|to|square|pawn|of)\s+$""", RegexOption.IGNORE_CASE)

    /** The SAN moves a question names, in order (squares after "on", "at" and the like are places, not moves). */
    fun questionMoves(question: String): List<String> = TOKEN.findAll(question)
        .filter { it.value.length > 2 || !LOCATION.containsMatchIn(question.substring(0, it.range.first)) }
        .map { InsightCheck.strip(it.value) }.toList()
}
