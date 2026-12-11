package app.luna.chess.llm

import java.util.concurrent.TimeoutException
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class LlamaRuntimeTest {
    private val fake = FakeNativeLlm()
    private var inputs = GateInputs(
        modelPresent = true, modelVerified = true, modelBytes = 229_312_224,
        isLowRamDevice = false, totalMemBytes = 8 * LlmGate.GIB, availMemBytes = 4 * LlmGate.GIB, lowMemory = false,
        cpuHasDotprod = true, thermalStatus = 0,
    )
    private val runtimes = ArrayList<LlamaRuntime>()

    private fun runtime(config: LlamaConfig = LlamaConfig("/models/m.gguf", "abc123")) =
        LlamaRuntime(config, fake, { inputs }).also { runtimes += it }

    @After fun closeAll() { runtimes.forEach { it.close() } }

    private fun level(name: String, brief: String) = listOf(
        ChatMessage(ChatRole.SYSTEM, "narrator.v1 $name"),
        ChatMessage(ChatRole.USER, "Verified: example."), ChatMessage(ChatRole.ASSISTANT, "Example answer."),
        ChatMessage(ChatRole.USER, brief),
    )
    private val opts = GenerationOptions(maxTokens = 50, temperature = 0.0)

    private suspend fun LlamaRuntime.text(m: List<ChatMessage>, o: GenerationOptions = opts) =
        generate(m, o).toList().joinToString("")

    private suspend fun LlamaRuntime.idle() = withTimeout(5000) { generating.first { !it } }

    @Test fun streamsAndLoadsLazily() = runBlocking<Unit> {
        val rt = runtime()
        assertEquals(RuntimeState.IDLE, rt.state.value)
        assertEquals(0, fake.loads.get())
        assertEquals("Hello world.", rt.text(level("beginner", "Brief 1")))
        assertEquals(RuntimeState.READY, rt.state.value)
        assertEquals(1, fake.loads.get())
        rt.text(level("beginner", "Brief 2"))
        assertEquals("loaded once", 1, fake.loads.get())
        assertEquals("abc123", rt.modelHash)
        assertEquals(400_000L * 1024, rt.peakMemoryBytes)
    }

    @Test fun utf8SplitAcrossTokensIsReassembled() = runBlocking<Unit> {
        val bytes = "Né 🙂 中".toByteArray(Charsets.UTF_8)
        fake.pieces = bytes.map { byteArrayOf(it) } // one byte per token
        val pieces = runtime().generate(level("b", "x"), opts).toList()
        assertEquals("Né 🙂 中", pieces.joinToString(""))
        assertTrue(pieces.none { '�' in it })
    }

    @Test fun prefixIsCachedPerLevelAndRestoredContextEqualsWholePrompt() = runBlocking<Unit> {
        val rt = runtime()
        val b1 = level("beginner", "Brief one")
        rt.text(b1)
        assertFalse(rt.lastReport!!.prefixHit)
        assertEquals(fake.bytesOf(ChatFormatter.render(b1)), fake.lastContext)

        val b2 = level("beginner", "Brief two")
        rt.text(b2)
        assertTrue(rt.lastReport!!.prefixHit)
        assertEquals(1, fake.evalPrefixCalls.get())
        assertEquals("restored prefix + suffix == whole prompt", fake.bytesOf(ChatFormatter.render(b2)), fake.lastContext)

        rt.text(level("intermediate", "Brief"))
        rt.text(level("advanced", "Brief"))
        assertEquals(3, fake.liveBlobs.size)
        rt.text(level("custom", "Brief")) // evicts the least recently used level (beginner)
        assertEquals(3, fake.liveBlobs.size)
        rt.text(level("beginner", "Brief three"))
        assertFalse("beginner was evicted", rt.lastReport!!.prefixHit)
    }

    @Test fun cacheOffEvaluatesWholePrompt() = runBlocking<Unit> {
        val rt = runtime(LlamaConfig("/m", prefixCache = false))
        val b = level("beginner", "Brief")
        rt.text(b); rt.text(b)
        assertEquals(0, fake.evalPrefixCalls.get())
        assertEquals(0, fake.liveBlobs.size)
        assertEquals(fake.bytesOf(ChatFormatter.render(b)), fake.lastContext)
    }

    @Test fun splitThatTokenizesDifferentlyFallsBackToWholePrompt() = runBlocking<Unit> {
        fake.mergeAcrossSplit = true
        val rt = runtime()
        val b = level("beginner", "Brief")
        rt.text(b); rt.text(b)
        assertEquals(0, fake.evalPrefixCalls.get())
        assertEquals(0, fake.liveBlobs.size)
        assertEquals(fake.bytesOf(ChatFormatter.render(b)), fake.lastContext)
        assertFalse(rt.lastReport!!.prefixHit)
    }

    @Test fun failedRestoreFallsBackAndStopsCachingThatPrefix() = runBlocking<Unit> {
        val rt = runtime()
        val b = level("beginner", "Brief")
        rt.text(b)
        fake.restoreFails = true
        rt.text(b)
        assertEquals(fake.bytesOf(ChatFormatter.render(b)), fake.lastContext)
        assertEquals(0, fake.liveBlobs.size)
        rt.text(b)
        assertEquals("no more restore attempts", 1, fake.restores.get())
    }

    @Test fun cancellingTheCollectorStopsWithinOneToken() = runBlocking<Unit> {
        fake.endless = true
        fake.tokenDelayMs = 5
        val rt = runtime()
        val got = rt.generate(level("b", "x"), GenerationOptions(1000, 0.0)).take(3).toList()
        assertEquals(3, got.size)
        rt.idle()
        val r = rt.lastReport!!
        assertEquals(NativeGenStats.CANCELLED, r.native.status)
        assertTrue("tokens after cancel: ${r.tokensAfterCancel}", r.tokensAfterCancel in 0..1)
        assertTrue(r.native.generatedTokens < 10)
        waitForFlagsFreed()
        assertEquals(0, fake.setAfterFree.get())
    }

    @Test fun gateFailureGivesTemplateWithoutLoading() = runBlocking<Unit> {
        inputs = inputs.copy(modelPresent = false)
        val rt = runtime()
        val e = runCatching { rt.text(level("b", "x")) }.exceptionOrNull()
        assertEquals(GateReason.NO_MODEL, (e as TemplateFallbackException).reason)
        assertEquals(0, fake.loads.get())
        assertEquals("transient reason keeps the runtime usable", RuntimeState.IDLE, rt.state.value)
        inputs = inputs.copy(modelPresent = true)
        assertEquals("Hello world.", rt.text(level("b", "x")))
    }

    @Test fun lowRamDeviceIsStickyTemplate() = runBlocking<Unit> {
        inputs = inputs.copy(isLowRamDevice = true)
        val rt = runtime()
        val e = runCatching { rt.ensureReady() }.exceptionOrNull() as TemplateFallbackException
        assertEquals(GateReason.LOW_RAM_DEVICE, e.reason)
        assertEquals(RuntimeState.TEMPLATE, rt.state.value)
        assertNotNull(rt.error)
        assertEquals(0, fake.loads.get())
    }

    @Test fun loadFailureIsStickyUntilReconfigure() = runBlocking<Unit> {
        fake.failLoad = true
        val rt = runtime()
        val e1 = runCatching { rt.text(level("b", "x")) }.exceptionOrNull() as TemplateFallbackException
        assertEquals(GateReason.LOAD_FAILED, e1.reason)
        assertEquals(RuntimeState.TEMPLATE, rt.state.value)
        val e2 = runCatching { rt.text(level("b", "x")) }.exceptionOrNull() as TemplateFallbackException
        assertEquals(GateReason.LOAD_FAILED, e2.reason)
        assertEquals("no second load attempt", 1, fake.loads.get())
        fake.failLoad = false
        rt.reconfigure("/models/other.gguf", "def456")
        assertEquals(RuntimeState.IDLE, rt.state.value)
        assertEquals("Hello world.", rt.text(level("b", "x")))
        assertEquals("def456", rt.modelHash)
    }

    @Test fun twoGenerationErrorsSwitchToTemplateAndUnload() = runBlocking<Unit> {
        fake.decodeErrors.set(2)
        val rt = runtime()
        repeat(2) {
            val e = runCatching { rt.text(level("b", "x")) }.exceptionOrNull()
            assertTrue("got $e", e is IllegalStateException)
        }
        assertEquals(RuntimeState.TEMPLATE, rt.state.value)
        assertEquals(1, fake.unloads.get())
        assertEquals(0, fake.liveBlobs.size)
        val e = runCatching { rt.text(level("b", "x")) }.exceptionOrNull() as TemplateFallbackException
        assertEquals(GateReason.GENERATION_ERRORS, e.reason)
    }

    @Test fun outputCapStopsGeneration() = runBlocking<Unit> {
        fake.endless = true
        val rt = runtime(LlamaConfig("/m", maxOutputChars = 20))
        val e = runCatching { rt.text(level("b", "x"), GenerationOptions(1000, 0.0)) }.exceptionOrNull()
        assertEquals("Narrator output too large", e?.message)
    }

    @Test fun timeoutCancelsAndCountsAsError() = runBlocking<Unit> {
        fake.endless = true
        fake.tokenDelayMs = 10
        val rt = runtime(LlamaConfig("/m", generationTimeoutMs = 100))
        val e = runCatching { rt.text(level("b", "x"), GenerationOptions(100_000, 0.0)) }.exceptionOrNull()
        assertTrue("got $e", e is TimeoutException)
        assertEquals(RuntimeState.READY, rt.state.value) // one error so far
    }

    @Test fun idleTimerUnloadsAndFreesState() = runBlocking<Unit> {
        val rt = runtime(LlamaConfig("/m", idleUnloadMs = 100))
        rt.text(level("b", "x"))
        withTimeout(5000) { rt.state.first { it == RuntimeState.IDLE } }
        assertEquals(1, fake.unloads.get())
        assertEquals(0, fake.liveBlobs.size)
        rt.text(level("b", "x"))
        assertEquals("reloads on demand", 2, fake.loads.get())
    }

    @Test fun stopUnloadsAndReleasesEverything() = runBlocking<Unit> {
        val rt = runtime()
        rt.text(level("a", "x")); rt.text(level("b", "x"))
        rt.stop()
        assertEquals(RuntimeState.IDLE, rt.state.value)
        assertEquals(1, fake.unloads.get())
        assertEquals(0, fake.liveBlobs.size)
        waitForFlagsFreed()
    }

    @Test fun onUsageReportsGeneratedTokens() = runBlocking<Unit> {
        var usage = -1
        runtime().text(level("b", "x"), GenerationOptions(50, 0.7, onUsage = { usage = it }))
        assertEquals(3, usage)
    }

    @Test fun concurrentRequestsAreSerialised() = runBlocking<Unit> {
        fake.tokenDelayMs = 5
        val rt = runtime()
        val a = async { rt.text(level("a", "x")) }
        val b = async { rt.text(level("b", "y")) }
        assertEquals("Hello world.", a.await())
        assertEquals("Hello world.", b.await())
        assertEquals(1, fake.loads.get())
    }

    @Test fun usesConfiguredThreads() = runBlocking<Unit> {
        runtime(LlamaConfig("/m", nThreads = 3)).ensureReady()
        assertEquals(3, fake.lastLoadThreads)
    }

    private fun waitForFlagsFreed() {
        val deadline = System.currentTimeMillis() + 5000
        while (fake.liveFlags.isNotEmpty() && System.currentTimeMillis() < deadline) Thread.sleep(5)
        if (fake.liveFlags.isNotEmpty()) fail("cancel flags leaked: ${fake.liveFlags.keys}")
    }
}
