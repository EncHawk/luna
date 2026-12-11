package app.luna.chess.llm

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LlmBenchmarkTest {
    private val gate = GateInputs(
        modelPresent = true, modelVerified = true, modelBytes = 229_312_224,
        isLowRamDevice = false, totalMemBytes = 8 * LlmGate.GIB, availMemBytes = 4 * LlmGate.GIB, lowMemory = false,
        cpuHasDotprod = true, thermalStatus = 0,
    )

    private fun briefs() = listOf("beginner", "intermediate", "advanced").flatMap { lvl ->
        (1..3).map { i ->
            BenchBrief("$lvl-$i", listOf(
                ChatMessage(ChatRole.SYSTEM, "narrator.v1 level $lvl"),
                ChatMessage(ChatRole.USER, "Verified: example."), ChatMessage(ChatRole.ASSISTANT, "Example."),
                ChatMessage(ChatRole.USER, "Task $i"),
            ))
        }
    }

    @Test fun runsAllAcceptanceStepsOnTheFake() = runBlocking<Unit> {
        val fake = FakeNativeLlm(endless = false, tokenDelayMs = 2)
        // The cancel probe needs more than 5 pieces.
        fake.pieces = List(20) { "w$it ".toByteArray() }
        val report = LlmBenchmark(fake, LlamaConfig("/m", nThreads = 4), { gate }, maxTokens = 40).run(briefs())

        assertEquals(9, report.briefs.size)
        assertTrue(report.streamOk)
        assertEquals("first brief of each level evaluates the prefix", 3, report.briefs.count { !it.prefixHit })
        assertTrue(report.cancel!!.ok)
        assertEquals(6, report.prefixEquality.size)
        assertTrue(report.prefixOk)
        assertTrue(report.lowRamGivesTemplate)
        assertEquals("LOW_RAM_DEVICE", report.lowRamReason)
        assertEquals(4, report.modelInfo.size)
        assertEquals(400_000L, report.peakRssKb)
        assertTrue(fake.liveBlobs.isEmpty())
        assertTrue(fake.liveFlags.isEmpty())

        @Suppress("UNCHECKED_CAST")
        val json = MiniJson.parse(report.toJson().toString()) as Map<String, Any?>
        @Suppress("UNCHECKED_CAST")
        val summary = json["summary"] as Map<String, Any?>
        assertEquals(true, summary["streamOk"])
        assertEquals(true, summary["cancelOk"])
        assertEquals(true, summary["prefixEqualOk"])
        assertEquals(true, summary["lowRamGivesTemplate"])
        assertEquals(9.0, summary["briefs"])
    }

    @Test fun prefixMismatchIsReported() = runBlocking<Unit> {
        val fake = FakeNativeLlm()
        fake.pieces = List(10) { "w$it ".toByteArray() }
        val bench = LlmBenchmark(fake, LlamaConfig("/m"), { gate }, maxTokens = 10)
        val report = bench.run(briefs())
        assertTrue(report.prefixOk)
        // Same fixture, but the whole-prompt runtime would answer differently: equality must fail.
        val diff = PrefixEquality("x", "restored", false, 3)
        assertFalse(report.copy(prefixEquality = listOf(diff)).prefixOk)
    }

    @Test fun jsonEscaping() {
        assertEquals("\"a\\\"b\\\\c\\nd\\u0001\"", Json.str("a\"b\\c\nd\u0001"))
        assertEquals("{\"x\":[1,2.500,null,true]}", Json.obj("x" to listOf(1, 2.5, null, true)).toString())
    }
}
