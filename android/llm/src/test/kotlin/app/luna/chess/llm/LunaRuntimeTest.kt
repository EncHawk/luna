package app.luna.chess.llm

import app.luna.chess.coach.luna.ChatMessage
import app.luna.chess.coach.luna.GenerationOptions
import app.luna.chess.coach.luna.LunaToolbox
import app.luna.chess.coach.luna.ToolCall
import app.luna.chess.core.LunaState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class LunaRuntimeTest {
    @get:Rule val temp = TemporaryFolder()
    private val gib = LunaGate.GIB
    private val good = GateInputs(true, false, 12 * gib, 6 * gib, true)

    @Test fun gateRefusesWithAReason() {
        assertNull(LunaGate.refusal(good))
        assertTrue(LunaGate.refusal(good.copy(modelVerified = false))!!.contains("Download"))
        assertTrue(LunaGate.refusal(good.copy(totalMemBytes = 4 * gib))!!.contains("6 GB"))
        assertTrue(LunaGate.refusal(good.copy(availMemBytes = gib))!!.contains("free memory"))
        assertTrue(LunaGate.refusal(good.copy(cpuHasDotprod = false))!!.contains("processor"))
    }

    @Test fun cpuFeaturesNeedEveryCore() {
        val both = "processor : 0\nFeatures : fp asimd fphp asimdhp asimddp i8mm\n\nprocessor : 1\nFeatures : fp asimd fphp asimdhp asimddp i8mm\n"
        assertTrue(CpuInfo.hasDotprod(both)); assertTrue(CpuInfo.hasI8mm(both))
        val mixed = both.replaceFirst(" i8mm", "")
        assertTrue(CpuInfo.hasDotprod(mixed)); assertFalse(CpuInfo.hasI8mm(mixed)); assertFalse(CpuInfo.hasDotprod(""))
        assertEquals(5, CpuInfo.performanceCores(listOf(2_000L, 2_000, 2_000, 2_800, 2_800, 2_800, 2_800, 3_200)))
        assertEquals(6, CpuInfo.performanceCores(List(8) { 3_000L })); assertEquals(4, CpuInfo.performanceCores(listOf(-1)))
    }

    private fun read(vararg data: String): Pair<List<String>, LlamaClient.StreamReader> {
        val pieces = ArrayList<String>(); val r = LlamaClient.StreamReader()
        r.read(data.joinToString("\n\n") { "data: $it" }.reader().buffered()) { pieces += it }
        return pieces to r
    }

    @Test fun streamsTextAndAssemblesToolCalls() {
        val (pieces, r) = read("""{"choices":[{"delta":{"role":"assistant","content":null}}]}""", """{"choices":[{"delta":{"content":"Na"}}]}""", """{"choices":[{"delta":{"content":"3"}}]}""",
            """{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"x","type":"function","function":{"name":"analyse","arguments":"{\"mo"}}]}}]}""",
            """{"choices":[{"delta":{"tool_calls":[{"index":0,"function":{"arguments":"ves\":[\"Nf6\"]}"}}]}}]}""", """{"choices":[{"finish_reason":"tool_calls","delta":{}}]}""", "[DONE]")
        assertEquals(listOf("Na", "3"), pieces); assertEquals("Na3", r.reply().content)
        assertEquals(listOf(ToolCall("analyse", mapOf("moves" to listOf("Nf6")))), r.reply().toolCalls)
        assertThrows(IOException::class.java) { read("""{"choices":[{"delta":{"content":"half"}}]}""") }
        assertThrows(IOException::class.java) { read("""{"error":{"message":"context full"}}""") }
    }

    @Test fun toolResultsAnswerTheirCalls() {
        val m = LlamaClient.request(listOf(ChatMessage("user", "q"), ChatMessage("assistant", "", listOf(ToolCall("analyse", mapOf("moves" to listOf("e4"))))), ChatMessage("tool", "{}", toolName = "analyse")),
            GenerationOptions(10, 0.3, listOf(LunaToolbox.DECLARATION)))
        val messages = m["messages"] as List<*>
        val call = ((messages[1] as Map<*, *>)["tool_calls"] as List<*>)[0] as Map<*, *>
        assertEquals("""{"moves":["e4"]}""", (call["function"] as Map<*, *>)["arguments"])
        assertEquals(call["id"], (messages[2] as Map<*, *>)["tool_call_id"]); assertTrue("tools" in m)
    }

    @Test fun aServerThatDiesReportsItsLastWords() {
        val bad = temp.newFile("server").apply { writeText("#!/bin/sh\necho 'cannot load model'\nexit 3\n"); setExecutable(true) }
        val e = assertThrows(IOException::class.java) { runBlocking { LlamaServer.start(ServerConfig(bad, bad, temp.root, 1)) } }
        assertTrue(e.message!!, e.message!!.contains("exit 3") && e.message!!.contains("cannot load model"))
    }

    /** Opt-in, on the Mac: the real model in a real llama-server, through the whole runtime. */
    @Test fun realModelAnswersCallsAreCancelledAndMemoryIsFreed() = runBlocking {
        val exe = System.getProperty("luna.hostLlamaServer"); val model = System.getProperty("luna.hostModel")
        assumeTrue("set -Pluna.hostLlamaServer and -Pluna.hostModel", exe != null && model != null)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        var idle = 60_000L
        val luna = LlamaLuna(scope, "Luna", { null }, { ServerConfig(File(exe!!), File(model!!), temp.root, 4) }, { idle })
        try {
            luna.ensureReady(); assertEquals(LunaState.READY, luna.status.value.state)
            val text = StringBuilder()
            val r = luna.chat(listOf(ChatMessage("system", "Answer in one short sentence."), ChatMessage("user", "What is a fork in chess?")), GenerationOptions(60, 0.0)) { text.append(it) }
            println("Luna: ${r.content}"); assertTrue(r.content.length > 10); assertEquals(r.content, text.toString())
            val tool = luna.chat(listOf(ChatMessage("system", "Call the analyse tool with the moves the player names."), ChatMessage("user", "Use the analyse tool on Nf6.")), GenerationOptions(80, 0.0, listOf(LunaToolbox.DECLARATION)))
            println("Tool: ${tool.toolCalls} ${tool.content}")
            val job = scope.async { luna.chat(listOf(ChatMessage("user", "Write a very long story.")), GenerationOptions(2000, 0.8)) }
            delay(1_500); val t = System.nanoTime(); job.cancel(); runCatching { job.await() }
            assertTrue("cancel is quick", (System.nanoTime() - t) / 1e9 < 3)
            idle = 100
            assertTrue(luna.chat(listOf(ChatMessage("user", "Say hi.")), GenerationOptions(10, 0.0)).content.isNotEmpty())
            delay(3_000); assertFalse(luna.ready); assertEquals(LunaState.ASLEEP, luna.status.value.state)
        } finally { luna.unload(); scope.cancel() }
    }
}
