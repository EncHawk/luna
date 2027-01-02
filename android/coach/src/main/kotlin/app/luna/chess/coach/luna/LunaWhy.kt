package app.luna.chess.coach.luna

/**
 * Luna's one short sentence about the best move, for a player in the middle of a game. She gets only what code found on
 * the board ([does]: "forks the king and a rook"), not her usual notes: with those she is quick to add a pin or a trade
 * that is not there, and in a single sentence there is no room to check such a claim against the lines.
 */
object LunaWhy {
    private const val MAX_TOKENS = 50
    private const val MAX_WORDS = 24
    private const val SYSTEM = "You are Luna, a friendly chess coach talking to the player. " +
        "Answer with one short sentence of at most 15 words. Say only what the facts say, in your own words, and add no other move, square, threat or reason."
    private val SENTENCE_END = Regex("""(?<=[.!?])\s+""")
    private val SQUARE = Regex("""(?<![\w])[a-h][1-8](?![\w])""")
    private val CAPITAL_PAWN = Regex("""^[A-H](?=x[a-h][1-8]|[1-8]\b)""")
    /** Words that claim something about the board: each must come from the facts. */
    private val CLAIM = Regex("""\b(pin|skewer|fork|discover|mat(?:e|ing)|checkmat|check|win|won|los|sacrific|gambit|trad|exchang|swap|threat|attack|captur|tak|undefended|unprotected|hang|trap|only|best|alternative|king|queen|rook|bishop|knight|pawn|piece|castl|promot|pass|file|diagonal|rank|centr|center|develop|space|endgame|equal|advantage|better|white|black)""", RegexOption.IGNORE_CASE)
    /** She talks about her instructions. */
    private val TOLD = Regex("""\bfacts?\b""", RegexOption.IGNORE_CASE)
    private val WITH_CHECK = Regex("""\bwith (?:a )?check\b""", RegexOption.IGNORE_CASE)
    /** Said with other words, but the same. */
    private val SAME = mapOf("captur" to listOf("tak"), "exchang" to listOf("trad"), "swap" to listOf("trad"), "center" to listOf("centr"), "develop" to listOf("into the game"),
        "castl" to listOf("king safe"), "piece" to listOf("knight", "bishop", "rook", "queen"), "unprotected" to listOf("loose"), "undefended" to listOf("loose"), "mate" to listOf("checkmate"), "best" to listOf(""))

    suspend fun ask(runtime: LunaRuntime, san: String, does: List<String>): String? {
        val messages = listOf(ChatMessage("system", SYSTEM), ChatMessage("user", "The best move is $san. Facts: ${does.joinToString("; ") { "it $it" }}. Why should I play it?"))
        for (temperature in listOf(0.4, 0.8)) sentence(runtime.chat(messages, GenerationOptions(MAX_TOKENS, temperature)).content, san, does)?.let { return it }
        return null
    }

    /** The first sentence, if it is whole, short, and says nothing that is not in the facts. */
    fun sentence(reply: String, san: String, does: List<String>): String? {
        val text = RatingTalk.drop(reply.trim().trim('"')).split(SENTENCE_END).first().trim().let { t -> CAPITAL_PAWN.replace(t) { it.value.lowercase() } }
        if (text.isEmpty() || text.last() !in ".!" || text.split(' ').size > MAX_WORDS) return null
        val facts = does.joinToString(" ").lowercase()
        val move = InsightCheck.strip(san)
        val rest = text.replace(san, " ").replace(move, " ")
        if (InsightCheck.SAN.containsMatchIn(rest) || SQUARE.findAll(rest).any { it.value !in facts }) return null
        if (TOLD.containsMatchIn(rest) || san == move && WITH_CHECK.containsMatchIn(rest)) return null
        val known = CLAIM.findAll(rest).all { c -> c.value.lowercase().let { w -> w in facts || SAME[w].orEmpty().any { it in facts } } }
        return text.takeIf { known }
    }
}
