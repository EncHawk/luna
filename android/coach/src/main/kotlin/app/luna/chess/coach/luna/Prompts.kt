package app.luna.chess.coach.luna

/**
 * The pinned prompts from the repository's top-level prompts/ folder, bundled as resources by :coach's build
 * (`syncPrompts`), so there is one copy of the text Luna was trained on. Port of server/insights/prompts.ts.
 */
object Prompts {
    val INSIGHTS: String by lazy { load("insights", "v1") }
    val MOVE_RULE: String by lazy { load("move-numbers", "v1") }
    val ANALYSE_TOOL: String by lazy { load("analyse-tool", "v1") }
    private val COACH_CHAT: String by lazy { load("coach-chat", "v2") }

    fun coachChat(brief: String): String =
        Regex("""\{\{(\w+)\}\}""").replace(COACH_CHAT) {
            when (val name = it.groupValues[1]) {
                "move_rule" -> MOVE_RULE
                "brief" -> brief
                else -> error("coach-chat uses unknown {{$name}}")
            }
        }

    private fun load(name: String, version: String): String {
        val path = "/app/luna/chess/coach/prompts/$name/$version.md"
        val source = checkNotNull(Prompts::class.java.getResourceAsStream(path)) { "Missing prompt $path" }
            .use { it.readBytes().toString(Charsets.UTF_8) }
        return parse(source)
    }

    /** Drops the frontmatter; paragraph lines join with spaces and blank lines become one newline. */
    fun parse(source: String): String {
        val match = checkNotNull(Regex("""^---\n([\s\S]*?)\n---\n([\s\S]*)$""").find(source.replace("\r\n", "\n"))) { "Prompt has no frontmatter" }
        return match.groupValues[2].trim().split(Regex("""\n\s*\n"""))
            .joinToString("\n") { p -> p.split("\n").joinToString(" ") { it.trim() } }
    }
}
