package app.luna.chess.llm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LlmGateTest {
    private val model = 229_312_224L // LFM2.5-350M-Q4_K_M.gguf
    private val ok = GateInputs(
        modelPresent = true, modelVerified = true, modelBytes = model,
        isLowRamDevice = false, totalMemBytes = 8 * LlmGate.GIB, availMemBytes = 3 * LlmGate.GIB, lowMemory = false,
        cpuHasDotprod = true, thermalStatus = 0,
    )

    private fun reason(i: GateInputs) = LlmGate.decide(i).reason

    @Test fun healthyPhoneUsesModel() {
        assertTrue(LlmGate.decide(ok).useModel)
    }

    @Test fun eachRuleGivesTemplate() {
        assertEquals(GateReason.NO_MODEL, reason(ok.copy(modelPresent = false)))
        assertEquals(GateReason.MODEL_UNVERIFIED, reason(ok.copy(modelVerified = false)))
        assertEquals(GateReason.LOW_RAM_DEVICE, reason(ok.copy(isLowRamDevice = true)))
        assertEquals(GateReason.TOTAL_RAM, reason(ok.copy(totalMemBytes = 3 * LlmGate.GIB - 1)))
        assertEquals(GateReason.AVAILABLE_RAM, reason(ok.copy(availMemBytes = 300 * LlmGate.MIB)))
        assertEquals(GateReason.LOW_MEMORY, reason(ok.copy(lowMemory = true)))
        assertEquals(GateReason.NO_DOTPROD, reason(ok.copy(cpuHasDotprod = false)))
        assertEquals(GateReason.THERMAL, reason(ok.copy(thermalStatus = LlmGate.THERMAL_STATUS_SEVERE)))
        assertEquals(GateReason.LOAD_FAILED, reason(ok.copy(loadFailed = true)))
        assertEquals(GateReason.GENERATION_ERRORS, reason(ok.copy(generationErrors = 2)))
        assertEquals(GateReason.USER_TEMPLATE, reason(ok.copy(userChoseTemplate = true)))
    }

    @Test fun boundaries() {
        assertTrue(LlmGate.decide(ok.copy(totalMemBytes = 3 * LlmGate.GIB)).useModel)
        assertTrue(LlmGate.decide(ok.copy(thermalStatus = LlmGate.THERMAL_STATUS_SEVERE - 1)).useModel)
        assertTrue(LlmGate.decide(ok.copy(generationErrors = 1)).useModel)
        val need = LlmGate.requiredAvailBytes(model)
        assertTrue(LlmGate.decide(ok.copy(availMemBytes = need)).useModel)
        assertEquals(GateReason.AVAILABLE_RAM, reason(ok.copy(availMemBytes = need - 1)))
    }

    @Test fun ramRuleIsDesktopFactorPlusHeadroom() {
        // 1.3 x 229,312,224 = 298,105,891.2 -> 298,105,892, plus 150 MiB.
        assertEquals(298_105_892L + 150 * LlmGate.MIB, LlmGate.requiredAvailBytes(model))
    }

    @Test fun firstFailingRuleWins() {
        assertEquals(GateReason.NO_MODEL, reason(ok.copy(modelPresent = false, cpuHasDotprod = false, isLowRamDevice = true)))
        assertEquals(GateReason.LOW_RAM_DEVICE, reason(ok.copy(isLowRamDevice = true, thermalStatus = 6)))
    }

    @Test fun stickyReasonsAreTheSessionWideOnes() {
        val sticky = GateReason.entries.filter { it.sticky }.toSet()
        assertEquals(
            setOf(GateReason.LOW_RAM_DEVICE, GateReason.TOTAL_RAM, GateReason.NO_DOTPROD, GateReason.LOAD_FAILED, GateReason.GENERATION_ERRORS),
            sticky,
        )
    }

    @Test fun cpuinfoDotprod() {
        val modern = """
            processor	: 0
            Features	: fp asimd evtstrm aes pmull sha1 sha2 crc32 atomics fphp asimdhp cpuid asimdrdm lrcpc dcpop asimddp
            processor	: 7
            Features	: fp asimd evtstrm aes pmull sha1 sha2 crc32 atomics fphp asimdhp cpuid asimdrdm lrcpc dcpop asimddp i8mm
        """.trimIndent()
        assertTrue(CpuInfo.hasAsimddp(modern))
        val a53 = "processor\t: 0\nFeatures\t: fp asimd evtstrm aes pmull sha1 sha2 crc32 cpuid\n"
        assertFalse(CpuInfo.hasAsimddp(a53))
        val mixed = modern + "\nprocessor\t: 8\nFeatures\t: fp asimd crc32\n"
        assertFalse(CpuInfo.hasAsimddp(mixed))
        assertFalse(CpuInfo.hasAsimddp(""))
        // `asimddp` must be a whole word.
        assertFalse(CpuInfo.hasAsimddp("Features\t: fp asimddpx\n"))
    }

    @Test fun performanceCores() {
        // Snapdragon 8 Gen 2 style 1+2+2+3: prime 3.19, 2x2.8, 2x2.8, 3x2.0 -> 5 fast cores, capped at 4.
        assertEquals(4, CpuInfo.performanceCores(listOf(2016000, 2016000, 2016000, 2803200, 2803200, 2803200, 2803200, 3187200)))
        // 6 little + 2 big (e.g. Snapdragon 7-series) -> 2.
        assertEquals(2, CpuInfo.performanceCores(List(6) { 1804800L } + List(2) { 2400000L }))
        // One cluster: all cores, capped.
        assertEquals(4, CpuInfo.performanceCores(List(8) { 2000000L }))
        assertEquals(2, CpuInfo.performanceCores(List(2) { 2000000L }))
        // Unreadable: a conservative default.
        assertEquals(2, CpuInfo.performanceCores(List(8) { -1L }))
    }
}
