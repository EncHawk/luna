package app.luna.chess.llm

/** What the phone and the model file look like, read just before loading. */
data class GateInputs(
    val modelVerified: Boolean,
    val isLowRamDevice: Boolean,
    val totalMemBytes: Long,
    val availMemBytes: Long,
    val cpuHasDotprod: Boolean,
)

/** Decides whether Luna can load, before 5 GB are mapped. Pure rules, tested on the host. */
object LunaGate {
    const val GIB = 1024L * 1024L * 1024L
    /**
     * The file is memory-mapped, and its 2.7 GB per-layer embedding table is only read where needed, so the working
     * set is about 3.5 GB. Phones sold with 6 GB report about 5.5 GiB; below that Luna would only thrash.
     */
    const val MIN_TOTAL_MEM = 5 * GIB + GIB / 4
    const val MIN_AVAILABLE_MEM = GIB + GIB / 2
    /** Repacked weights answer faster but are a second, unmapped copy (about 2.5 GB). */
    const val REPACK_TOTAL_MEM = 10 * GIB

    /** Null when Luna may load, else the reason to show the player. */
    fun refusal(i: GateInputs): String? = when {
        !i.modelVerified -> "Luna's model is not on this phone yet. Download it in Settings → Luna model."
        !i.cpuHasDotprod -> "This phone's processor is too old to run Luna."
        i.isLowRamDevice || i.totalMemBytes < MIN_TOTAL_MEM -> "Luna needs a phone with at least 6 GB of memory; this one has ${gib(i.totalMemBytes)}."
        i.availMemBytes < MIN_AVAILABLE_MEM -> "Not enough free memory to wake Luna (${gib(i.availMemBytes)} free). Close some apps and try again."
        else -> null
    }

    private fun gib(bytes: Long) = "%.1f GB".format(java.util.Locale.ROOT, bytes.toDouble() / GIB)
}

/** Parsing for /proc/cpuinfo and cpufreq. */
object CpuInfo {
    /** True when every core's `Features` line lists all [names]; one core without them would crash the process. */
    fun hasAll(cpuinfo: String, vararg names: String): Boolean {
        val cores = cpuinfo.lineSequence()
            .filter { it.substringBefore(':').trim().equals("Features", ignoreCase = true) }
            .map { it.substringAfter(':').trim().split(Regex("\\s+")).toSet() }.toList()
        return cores.isNotEmpty() && cores.all { it.containsAll(names.toList()) }
    }

    fun hasDotprod(cpuinfo: String) = hasAll(cpuinfo, "asimddp")
    /** What the faster build is compiled for (armv8.2-a+dotprod+i8mm+fp16). */
    fun hasI8mm(cpuinfo: String) = hasAll(cpuinfo, "asimddp", "i8mm", "asimdhp", "fphp")

    /** Cores faster than the slowest cluster, capped at [cap]; all cores when there is one cluster. */
    fun performanceCores(maxFreqsKhz: List<Long>, cap: Int = 6): Int {
        val known = maxFreqsKhz.filter { it > 0 }
        if (known.isEmpty()) return 4
        val fast = known.count { it > known.min() }
        return (if (fast == 0) known.size else fast).coerceIn(1, cap)
    }
}
