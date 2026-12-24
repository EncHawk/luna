package app.luna.chess.llm

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class ChatFormatterTest {
    private fun sys(t: String) = ChatMessage(ChatRole.SYSTEM, t)
    private fun user(t: String) = ChatMessage(ChatRole.USER, t)
    private fun bot(t: String) = ChatMessage(ChatRole.ASSISTANT, t)

    private val brief = listOf(
        sys("narrator.v1\nBe brief."),
        user("Verified: A."), bot("Example A."),
        user("Verified: B."), bot("Example B."),
        user("Task: why_best. Level: beginner."),
    )

    @Test fun rendersLfm2Template() {
        assertEquals(
            "<|startoftext|><|im_start|>system\nnarrator.v1\nBe brief.<|im_end|>\n" +
                "<|im_start|>user\nVerified: A.<|im_end|>\n<|im_start|>assistant\nExample A.<|im_end|>\n" +
                "<|im_start|>user\nVerified: B.<|im_end|>\n<|im_start|>assistant\nExample B.<|im_end|>\n" +
                "<|im_start|>user\nTask: why_best. Level: beginner.<|im_end|>\n<|im_start|>assistant\n",
            ChatFormatter.render(brief),
        )
    }

    @Test fun splitPutsSystemAndExamplesInPrefixAndBriefInSuffix() {
        val (prefix, suffix) = ChatFormatter.split(brief)
        assertTrue(prefix.endsWith("Example B.<|im_end|>\n"))
        assertEquals("<|im_start|>user\nTask: why_best. Level: beginner.<|im_end|>\n<|im_start|>assistant\n", suffix)
        assertEquals(ChatFormatter.render(brief), prefix + suffix)
    }

    @Test fun samePrefixForDifferentBriefsOfOneLevel() {
        val other = brief.dropLast(1) + user("Task: why_mistake. Level: beginner.")
        assertEquals(ChatFormatter.split(brief).first, ChatFormatter.split(other).first)
    }

    @Test fun noSystemMessage() {
        assertEquals(
            "<|startoftext|><|im_start|>user\nHello<|im_end|>\n<|im_start|>assistant\n",
            ChatFormatter.render(listOf(user("Hello"))),
        )
    }

    @Test fun emptySystemPromptIsOmitted() {
        assertEquals(
            "<|startoftext|><|im_start|>user\nHi<|im_end|>\n<|im_start|>assistant\n",
            ChatFormatter.render(listOf(sys(""), user("Hi"))),
        )
    }

    @Test fun reasoningIsDroppedFromEarlierAssistantTurnsOnly() {
        val r = ChatFormatter.render(
            listOf(sys("S"), user("U1"), bot("<think>x</think>  A1 "), user("U2"), bot("<think>keep</think> A2")),
        )
        assertTrue(r.contains("<|im_start|>assistant\nA1<|im_end|>"))
        assertTrue(r.contains("<|im_start|>assistant\n<think>keep</think> A2<|im_end|>"))
        assertTrue(r.endsWith("<|im_start|>assistant\n"))
    }

    /** The A1 fixture rendered from the GGUF's own template (android/parity/chat-template.json). */
    @Test fun matchesParityFixture() {
        val dir = System.getProperty("luna.parityDir")
        val file = dir?.let { File(it, "chat-template.json") }
        assumeTrue("parity fixture not on this branch yet", file != null && file.isFile)
        @Suppress("UNCHECKED_CAST")
        val root = MiniJson.parse(file!!.readText()) as Map<String, Any?>
        @Suppress("UNCHECKED_CAST")
        val conversations = root["conversations"] as List<Map<String, Any?>>
        assertTrue(conversations.isNotEmpty())
        for (c in conversations) {
            @Suppress("UNCHECKED_CAST")
            val messages = (c["messages"] as List<Map<String, Any?>>).map { m ->
                ChatMessage(ChatRole.entries.first { it.wire == m["role"] }, m["content"] as String)
            }
            val expected = c["rendered"] as String
            assertEquals(c["name"].toString(), expected, ChatFormatter.render(messages))
            val (p, s) = ChatFormatter.split(messages)
            assertEquals(c["name"].toString(), expected, p + s)
        }
    }
}
