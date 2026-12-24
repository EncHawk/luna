package app.luna.chess.llm

/**
 * Renders the LFM2 chat template embedded in LFM2.5-350M-Q4_K_M.gguf (`tokenizer.chat_template`,
 * sha256 013eed60…1531), restricted to what the narrator sends: string contents, no tools,
 * add_generation_prompt = true. Checked against android/parity/chat-template.json.
 *
 *     <|startoftext|><|im_start|>system\n{system}<|im_end|>\n
 *     <|im_start|>{role}\n{content}<|im_end|>\n ...
 *     <|im_start|>assistant\n
 *
 * The BOS token is part of the rendered text, so the runtime tokenizes with add_special = false and
 * parse_special = true (exactly one BOS, like llama-server).
 */
object ChatFormatter {
    const val BOS = "<|startoftext|>"
    const val IM_START = "<|im_start|>"
    const val IM_END = "<|im_end|>"
    private const val THINK_END = "</think>"

    fun render(messages: List<ChatMessage>, addGenerationPrompt: Boolean = true): String {
        val (prefix, suffix) = split(messages, addGenerationPrompt)
        return prefix + suffix
    }

    /**
     * Splits the rendered conversation before the last user turn. The prefix (BOS, system prompt, worked
     * examples) is identical for every brief of one level, so its evaluated state can be cached; the
     * suffix is the brief plus the assistant header. prefix + suffix == [render]. The split falls on a
     * special token, so tokenizing the halves separately gives the same tokens as the whole (the runtime
     * still checks this once per prefix).
     */
    fun split(messages: List<ChatMessage>, addGenerationPrompt: Boolean = true): Pair<String, String> {
        var systemPrompt = ""
        var rest = messages
        if (messages.isNotEmpty() && messages[0].role == ChatRole.SYSTEM) {
            systemPrompt = messages[0].content
            rest = messages.drop(1)
        }
        val lastAssistant = rest.indexOfLast { it.role == ChatRole.ASSISTANT }
        val lastUser = rest.indexOfLast { it.role == ChatRole.USER }
        val cut = if (lastUser >= 0) lastUser else rest.size

        val prefix = StringBuilder(BOS)
        if (systemPrompt.isNotEmpty()) prefix.append(IM_START).append("system\n").append(systemPrompt).append(IM_END).append('\n')
        val suffix = StringBuilder()
        rest.forEachIndexed { i, m ->
            var content = m.content
            // The template drops reasoning from all but the last assistant turn.
            if (m.role == ChatRole.ASSISTANT && i != lastAssistant && content.contains(THINK_END)) {
                content = content.substringAfterLast(THINK_END).trim(::isJinjaSpace)
            }
            (if (i < cut) prefix else suffix)
                .append(IM_START).append(m.role.wire).append('\n').append(content).append(IM_END).append('\n')
        }
        if (addGenerationPrompt) suffix.append(IM_START).append("assistant\n")
        return prefix.toString() to suffix.toString()
    }

    /** Jinja's `trim` uses Python's str.strip(): Unicode whitespace. */
    private fun isJinjaSpace(c: Char): Boolean = c.isWhitespace()
}
