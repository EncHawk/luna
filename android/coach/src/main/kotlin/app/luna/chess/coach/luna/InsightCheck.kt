package app.luna.chess.coach.luna

import app.luna.chess.coach.chess.Position

data class CheckResult(val ok: Boolean, val reasons: List<String>, val words: Int = 0)

/**
 * Port of server/insights/check.ts: the hardcoded gate for Luna's prose. Every rule is a fact that can be checked
 * against the engine features; anything unverifiable is a reason.
 */
object InsightCheck {
    private const val MIN_WORDS = 40
    private const val MAX_WORDS = 160

    internal val SAN = Regex("""(?<![\w])(?:O-O-O|O-O|[KQRBN][a-h]?[1-8]?x?[a-h][1-8]|[a-h]x[a-h][1-8](?:=[QRBN])?|[a-h][1-8]=[QRBN])[+#]?(?![\w-])""")
    private val SQUARE = Regex("""(?<![\w])[a-h][1-8](?![\w])""")
    private val PIECE_ON = Regex("""\b(king|queen|rook|bishop|knight|pawn)s?\s+(?:on|from|at)\s+([a-h][1-8])\b""", RegexOption.IGNORE_CASE)
    private val SQUARE_PIECE = Regex("""\b([a-h][1-8])[- ](king|queen|rook|bishop|knight|pawn)\b""", RegexOption.IGNORE_CASE)
    private val BANNED: List<Pair<Regex, String>> = listOf(
        Regex("""\b(stockfish|maia|lc0|engines?|centipawns?|depth|the information|the notes)\b""", RegexOption.IGNORE_CASE) to "mentions tooling or the prompt",
        Regex("""\d+(?:\.\d+)?\s?%|\bpercent\b""", RegexOption.IGNORE_CASE) to "quotes a percentage",
        Regex("(?<![\\w])[+\\-\u2212]\\d+(?:\\.\\d+)?\\b") to "quotes a numeric evaluation",
        Regex("""^\s*(?:[-*#>]|\d+[.)])\s""", RegexOption.MULTILINE) to "uses list or heading markup",
        Regex("""\*\*|__|`""") to "uses markdown",
        Regex("""\b\d+\.{1,3}\s?(?:[KQRBN]?[a-h]|O-O)""") to "uses move numbers",
    )
    private val PIECES = mapOf("king" to "k", "queen" to "q", "rook" to "r", "bishop" to "b", "knight" to "n", "pawn" to "p")
    private val SUFFIX = Regex("[+#!?]+$")
    internal fun strip(san: String): String = SUFFIX.replace(san, "")
    private val SENTENCE_BREAK = Regex("""(?<=[.!?])\s+""")
    private val SPACES = Regex("""\s+""")
    private val MATE_WORD = Regex("""\b(?:mate|mates|mated|checkmate|mating)\b""", RegexOption.IGNORE_CASE)
    private val EQUAL_CLAIM = Regex("""\b(?:position|game|it) is (?:roughly |about |dead )?(?:equal|level|balanced)\b""", RegexOption.IGNORE_CASE)
    private val POPULAR_CLAIM = Regex(
        """\b(?:most (?:players|people)|(?<!(?:second|third|next) )most (?:popular|common)|(?:the )?(?:usual|typical|natural) (?:choice|reply|move))\b""",
        RegexOption.IGNORE_CASE,
    )
    private val HARD_CLAIM = Regex("""\b(?:hard|difficult|tough|tricky) to (?:find|spot|see)|easy to (?:miss|overlook)|few players\b""", RegexOption.IGNORE_CASE)
    private val PLAYERS_CLAIM = Regex("""\b(?:players?|people|popular|popularity|commonly|usual(?:ly)? (?:choice|reply|move))\b""", RegexOption.IGNORE_CASE)
    private val PAWN_PUSH = Regex("^[a-h][1-8]$")

    private class Claim(val re: Regex, val min: Int, val label: String)

    private val CLAIMS = listOf(
        Claim(Regex("""\b(White|Black)\b[^.;]{0,40}?\b(?:is (?:completely |simply |totally )?(?:winning|won)|wins the game|has a (?:winning|decisive|crushing) |is (?:crushing|dominating))"""), 75, "winning"),
        Claim(Regex("""\b(White|Black)\b[^.;]{0,40}?\b(?:is (?:clearly |much |slightly |a bit |somewhat )?better|stands better|has (?:the|an?) (?:upper hand|advantage|edge|initiative)|is in control)"""), 55, "better"),
        Claim(Regex("""\b(White|Black)\b[^.;]{0,25}?\b(?:is (?:losing|lost|in (?:big |serious )?trouble)|is worse)"""), -1, "losing"),
    )

    private class Allowed(val moves: Set<String>, val squares: Set<String>, val placements: Set<String>, val mate: Boolean)

    private fun allowed(f: InsightFeatures): Allowed {
        val moves = HashSet<String>()
        val squares = HashSet<String>()
        val placements = HashSet<String>()
        fun place(p: Position) = p.pieces().forEach { squares += it.square; placements += "${it.type}@${it.square}" }
        fun ends(uci: String) { squares += uci.substring(0, 2); squares += uci.substring(2, 4) }
        fun walk(fen: String, pvUci: List<String>, pvSan: List<String>) {
            pvSan.forEach { moves += strip(it) }
            // A line that cannot be replayed adds its moves but no squares, rather than failing the whole check.
            try {
                var p = Position.fromStrictFen(fen)
                for (uci in pvUci) { ends(uci); p = p.play(uci); place(p) }
            } catch (_: RuntimeException) { /* stop at the first unplayable move */ }
        }
        place(Position.fromStrictFen(f.fen))
        for (line in f.lines) walk(line.fen ?: f.fen, line.pvUci, line.pvSan)
        for (m in f.human?.moves.orEmpty()) { moves += strip(m.san); ends(m.uci) }
        f.lastMove?.let { moves += strip(it.san); ends(it.uci); place(Position.fromStrictFen(it.fenBefore)) }
        f.threat?.let { walk(it.fen, it.pvUci, it.pvSan) }
        for (fact in f.facts) { squares += fact.squares; SAN.findAll(fact.text).forEach { moves += strip(it.value) } }
        val mate = f.eval.mate != null || f.lines.any { l -> l.score.mate != null || l.pvSan.any { it.endsWith("#") } } ||
            f.threat?.pvSan.orEmpty().any { it.endsWith("#") } || f.facts.any { it.text.contains("mate", ignoreCase = true) }
        return Allowed(moves, squares, placements, mate)
    }

    /** A side's winning chances (0-100) under one score. */
    private fun edgeFor(score: InsightScore, side: String): Double {
        if (score.mate != null && score.mate != 0) return if ((score.mate > 0) == (side == "White")) 100.0 else 0.0
        return if (side == "White") score.winPct else 100 - score.winPct
    }

    fun check(text: String, f: InsightFeatures): CheckResult {
        val reasons = LinkedHashSet<String>()
        val trimmed = text.trim()
        val words = if (trimmed.isEmpty()) 0 else trimmed.split(SPACES).size
        if (words < MIN_WORDS || words > MAX_WORDS) reasons += "length $words words (want $MIN_WORDS-$MAX_WORDS)"
        for ((re, why) in BANNED) if (re.containsMatchIn(trimmed)) reasons += why
        val a = allowed(f)

        val sanMatches = SAN.findAll(trimmed).toList()
        for (m in sanMatches) if (strip(m.value) !in a.moves) reasons += "move ${m.value} is not in the lines or candidates"
        for (m in SQUARE.findAll(trimmed)) {
            if (sanMatches.any { m.range.first in it.range }) continue
            if (m.value !in a.squares) reasons += "square ${m.value} plays no part in the position or lines"
        }
        val placed = PIECE_ON.findAll(trimmed).map { it.groupValues[1] to it.groupValues[2] } +
            SQUARE_PIECE.findAll(trimmed).map { it.groupValues[2] to it.groupValues[1] }
        for ((piece, square) in placed) {
            val name = piece.lowercase()
            if ("${PIECES[name]}@$square" !in a.placements) reasons += "no $name is on $square in the position or lines"
        }

        val bestSan = f.lines.first().san
        val best = strip(bestSan)
        // A bare pawn push ("b5") reads like a square, so SAN alone cannot find it: match it literally.
        val namesBest = sanMatches.any { strip(it.value) == best } ||
            PAWN_PUSH.matches(best) && Regex("(?<![\\w])$best[+#]?(?![\\w])").containsMatchIn(trimmed)
        if (!namesBest) reasons += "does not name the best move $bestSan"
        if (MATE_WORD.containsMatchIn(trimmed) && !a.mate) reasons += "mentions mate without a mating line"

        // A claim may describe the position itself or, in a sentence that names an alternative, the position after it.
        val sentences = trimmed.split(SENTENCE_BREAK)
        for (sentence in sentences) {
            val named = SAN.findAll(sentence).map { strip(it.value) }.toSet()
            val scores = listOf(f.eval) + f.lines.drop(1).filter { it.fen != null || strip(it.san) in named }.map { it.score }
            for (claim in CLAIMS) for (m in claim.re.findAll(sentence)) {
                val side = m.groupValues[1]
                if (scores.none { s -> edgeFor(s, side).let { if (claim.min < 0) it <= 45 else it >= claim.min } }) {
                    reasons += "says $side is ${claim.label} but the assessment disagrees"
                }
            }
            if (EQUAL_CLAIM.containsMatchIn(sentence) && scores.none { maxOf(it.winPct, 100 - it.winPct) < 70 && it.mate == null }) {
                reasons += "calls a decided position equal"
            }
        }

        val human = f.human
        val humanTop = human?.moves?.firstOrNull()?.let { strip(it.san) }
        val bestProb = human?.moves?.firstOrNull { strip(it.san) == best }?.prob ?: 0.0
        for (sentence in sentences) {
            val sans = SAN.findAll(sentence).map { strip(it.value) }.toList()
            if (POPULAR_CLAIM.containsMatchIn(sentence) && sans.isNotEmpty() && (humanTop == null || humanTop !in sans)) {
                reasons += "credits a move as most popular that is not the top human choice"
            }
        }
        if (HARD_CLAIM.containsMatchIn(trimmed) && (human == null || "hard_to_find" !in human.flags && bestProb >= 15)) {
            reasons += "calls the best move hard to find without human evidence"
        }
        if (human == null && PLAYERS_CLAIM.containsMatchIn(trimmed)) {
            reasons += "talks about what players choose, but there is no human-move data at this rating"
        }
        return CheckResult(reasons.isEmpty(), reasons.toList(), words)
    }

    private val INSIGHT_ONLY = Regex("^(?:length |does not name the best move)")

    /** A follow-up's length and whether it names the best move are free; everything else is still checked. */
    fun checkReply(text: String, f: InsightFeatures, insight: Boolean): CheckResult {
        val result = check(text, f)
        val reasons = if (insight) result.reasons else result.reasons.filterNot { INSIGHT_ONLY.containsMatchIn(it) }
        return CheckResult(reasons.isEmpty(), reasons, result.words)
    }
}
