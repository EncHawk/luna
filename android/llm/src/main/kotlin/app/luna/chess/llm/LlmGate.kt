package app.luna.chess.llm

/**
 * Why a request falls back to template mode (SPEC-ANDROID.md 2.4, "Template-only fallback", rules 1-6).
 * [sticky] reasons keep the runtime in [RuntimeState.TEMPLATE] for the session; the others are re-checked
 * on every request because they change (memory pressure, temperature).
 */
enum class GateReason(val rule: Int, val sticky: Boolean) {
    NO_MODEL(1, false),
    MODEL_UNVERIFIED(1, false),
    LOW_RAM_DEVICE(2, true),
    TOTAL_RAM(2, true),
    AVAILABLE_RAM(2, false),
    LOW_MEMORY(2, false),
    NO_DOTPROD(3, true),
    THERMAL(4, false),
    LOAD_FAILED(5, true),
    GENERATION_ERRORS(5, true),
    USER_TEMPLATE(6, false),
}

/** Everything the gate needs, collected by [DeviceProbe] on the phone or built directly in tests. */
data class GateInputs(
    val modelPresent: Boolean,
    /** SHA-256 and size match the manifest entry (ModelStore verification). */
    val modelVerified: Boolean,
    val modelBytes: Long,
    val isLowRamDevice: Boolean,
    val totalMemBytes: Long,
    val availMemBytes: Long,
    val lowMemory: Boolean,
    /** Every core's /proc/cpuinfo Features line has `asimddp` (checked before System.loadLibrary). */
    val cpuHasDotprod: Boolean,
    /** PowerManager.currentThermalStatus (0 = none … 6 = shutdown); 0 below API 29. */
    val thermalStatus: Int,
    val loadFailed: Boolean = false,
    val generationErrors: Int = 0,
    val userChoseTemplate: Boolean = false,
)

data class GateDecision(val reason: GateReason?, val message: String) {
    val useModel: Boolean get() = reason == null

    companion object {
        val OK = GateDecision(null, "ok")
    }
}

/** The CPU/RAM/thermal gate. Pure: no android.*, so the rules are unit-tested on the host. */
object LlmGate {
    const val MIB = 1024L * 1024L
    const val GIB = 1024L * MIB
    const val MIN_TOTAL_MEM = 3 * GIB
    const val HEADROOM_BYTES = 150 * MIB
    /** PowerManager.THERMAL_STATUS_SEVERE. */
    const val THERMAL_STATUS_SEVERE = 3
    const val MAX_GENERATION_ERRORS = 2

    /** The desktop 1.3x rule plus a fixed Android headroom. */
    fun requiredAvailBytes(modelBytes: Long): Long = (modelBytes * 13 + 9) / 10 + HEADROOM_BYTES

    /** First failing rule in spec order, or [GateDecision.OK]. */
    fun decide(i: GateInputs): GateDecision {
        fun no(r: GateReason, msg: String) = GateDecision(r, msg)
        return when {
            !i.modelPresent -> no(GateReason.NO_MODEL, "No narrator model is imported. Using template mode.")
            !i.modelVerified -> no(GateReason.MODEL_UNVERIFIED, "The model file does not match its manifest hash or size. Using template mode.")
            i.isLowRamDevice -> no(GateReason.LOW_RAM_DEVICE, "This phone reports itself as a low-RAM device. Using template mode.")
            i.totalMemBytes < MIN_TOTAL_MEM -> no(GateReason.TOTAL_RAM, "The phone has ${mb(i.totalMemBytes)} of RAM; the model needs at least ${mb(MIN_TOTAL_MEM)}. Using template mode.")
            i.availMemBytes < requiredAvailBytes(i.modelBytes) -> no(GateReason.AVAILABLE_RAM, "Needs ${mb(requiredAvailBytes(i.modelBytes))} free, ${mb(i.availMemBytes)} available. Using template mode.")
            i.lowMemory -> no(GateReason.LOW_MEMORY, "The system is low on memory. Using template mode.")
            !i.cpuHasDotprod -> no(GateReason.NO_DOTPROD, "This CPU lacks the dot-product instructions the narrator build needs. Using template mode.")
            i.thermalStatus >= THERMAL_STATUS_SEVERE -> no(GateReason.THERMAL, "The phone is too hot to run the model. Using template mode.")
            i.loadFailed -> no(GateReason.LOAD_FAILED, "The model failed to load. Using template mode for this session.")
            i.generationErrors >= MAX_GENERATION_ERRORS -> no(GateReason.GENERATION_ERRORS, "The model failed twice. Using template mode for this session.")
            i.userChoseTemplate -> no(GateReason.USER_TEMPLATE, "Template mode is selected in Settings.")
            else -> GateDecision.OK
        }
    }

    private fun mb(bytes: Long) = "${bytes / MIB} MB"
}

/** Parsing for /proc/cpuinfo and cpufreq, kept pure for host tests. */
object CpuInfo {
    /**
     * True when every `Features` line lists `asimddp`. A heterogeneous SoC where one cluster lacks it
     * would crash on that cluster, so one missing line means no.
     */
    fun hasAsimddp(cpuinfo: String): Boolean {
        val features = cpuinfo.lineSequence()
            .filter { it.substringBefore(':').trim().equals("Features", ignoreCase = true) }
            .map { it.substringAfter(':').trim().split(Regex("\\s+")).toSet() }
            .toList()
        return features.isNotEmpty() && features.all { "asimddp" in it }
    }

    /**
     * Number of performance cores: cores whose cpuinfo_max_freq is above the slowest cluster's, capped at
     * [cap] (spec 2.4 "Threads"). A single-cluster SoC uses all its cores. Unreadable entries (<= 0) are ignored.
     */
    fun performanceCores(maxFreqsKhz: List<Long>, cap: Int = 4): Int {
        val known = maxFreqsKhz.filter { it > 0 }
        if (known.isEmpty()) return 2
        val slowest = known.min()
        val fast = known.count { it > slowest }
        val n = if (fast == 0) known.size else fast
        return n.coerceIn(1, cap)
    }
}
