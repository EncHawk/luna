package app.luna.chess.coach.luna

/**
 * Port of server/insights/rating.ts. Luna learned to tag claims with the player's rating ("hard to find at this
 * rating"); the player should not see that, so the phrases are removed from every answer in code.
 */
object RatingTalk {
    private const val LEVEL = """(?:this|that|your|the given|their|the player's|a (?:club|similar)) (?:rating|level)"""
    private const val MARK = "\u0000"
    private val RULES: List<Pair<Regex, String>> = listOf(
        "(^|[.!?]\\s+)(?:at|for|around|near) $LEVEL,?\\s*" to "$1$MARK",
        ",?\\s+(?:at|for|around|near|of|from) $LEVEL\\b" to "",
        "\\s+rated (?:about |around |near )?\\d{4}\\b" to "",
        "\\b(a|an|the) \\d{4}(?:-rated)? (players?|opponents?)\\b" to "$1 $2",
        "\\b(?:at|around|near) (?:the )?\\d{4}(?: level| rating)?\\b,?\\s*" to "",
        ",?\\s*\\b$LEVEL\\b" to "",
    ).map { (pattern, to) -> Regex(pattern, RegexOption.IGNORE_CASE) to to }
    private val OPENING = Regex("$MARK(\\S+)")
    private val STARTS_WITH_MOVE = Regex("^[a-h](?:x|[1-8])")

    fun drop(text: String): String {
        var out = text
        for ((re, to) in RULES) out = re.replace(out, to)
        // Capitalise a sentence whose opening phrase was removed, unless it now starts with a move ("dxc3", "e5").
        out = OPENING.replace(out) {
            val word = it.groupValues[1]
            if (STARTS_WITH_MOVE.containsMatchIn(word)) word else word.substring(0, 1).uppercase() + word.substring(1)
        }
        return out.replace(Regex("[ \\t]{2,}"), " ").replace(Regex("\\s+([,.;:!?])"), "$1").replace(Regex(",([.!?])"), "$1").trim()
    }
}
