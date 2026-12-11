package app.luna.chess.llm

import android.app.ActivityManager
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.PowerManager
import java.io.File

/**
 * Reads the facts [LlmGate] needs from the phone (spec 2.4 template rules 2-4) and the thread count.
 * Reads /proc/cpuinfo only, so it is safe to call before libluna_llm.so is loaded (rule 3).
 */
class DeviceProbe(context: Context) {
    private val app = context.applicationContext

    /** Every core reports `asimddp`. Unreadable cpuinfo counts as no (template mode, never a SIGILL). */
    val cpuHasDotprod: Boolean by lazy {
        runCatching { CpuInfo.hasAsimddp(File("/proc/cpuinfo").readText()) }.getOrDefault(false)
    }

    /** cpuinfo_max_freq per core in kHz; -1 where unreadable. */
    fun maxFreqsKhz(): List<Long> {
        val cpus = File("/sys/devices/system/cpu").listFiles { f -> CPU_DIR.matches(f.name) }.orEmpty()
        return cpus.sortedBy { it.name.removePrefix("cpu").toInt() }.map { cpu ->
            runCatching { File(cpu, "cpufreq/cpuinfo_max_freq").readText().trim().toLong() }.getOrDefault(-1L)
        }
    }

    /** Performance cores, capped at 4 (spec 2.4 "Threads"). */
    fun narratorThreads(): Int = CpuInfo.performanceCores(maxFreqsKhz())

    fun thermalStatus(): Int =
        if (Build.VERSION.SDK_INT >= 29) app.getSystemService(PowerManager::class.java).currentThermalStatus else 0

    /**
     * Gate inputs for [model]. [verified] comes from the model store (SHA-256 and size match the manifest).
     * [fakeLowRam] simulates `isLowRamDevice` for the A8 acceptance check.
     */
    fun gateInputs(model: File?, verified: Boolean, userChoseTemplate: Boolean, fakeLowRam: Boolean = false): GateInputs {
        val am = app.getSystemService(ActivityManager::class.java)
        val mem = ActivityManager.MemoryInfo().also(am::getMemoryInfo)
        val present = model != null && model.isFile
        return GateInputs(
            modelPresent = present,
            modelVerified = present && verified,
            modelBytes = if (present) model!!.length() else 0L,
            isLowRamDevice = fakeLowRam || am.isLowRamDevice,
            totalMemBytes = mem.totalMem,
            availMemBytes = mem.availMem,
            lowMemory = mem.lowMemory,
            cpuHasDotprod = cpuHasDotprod,
            thermalStatus = thermalStatus(),
            userChoseTemplate = userChoseTemplate,
        )
    }

    private companion object {
        val CPU_DIR = Regex("cpu\\d+")
    }
}

/**
 * Unloads the model on memory pressure and when the app goes to the background (spec 2.4 "Lifecycle"):
 * TRIM_MEMORY_RUNNING_LOW (10) and above, which includes TRIM_MEMORY_UI_HIDDEN (20).
 * Register with `Application.registerComponentCallbacks`.
 */
class LlmTrimCallbacks(private val runtime: LlamaRuntime) : ComponentCallbacks2 {
    override fun onTrimMemory(level: Int) {
        if (level >= TRIM_RUNNING_LOW) runtime.stopAsync()
    }

    override fun onConfigurationChanged(newConfig: Configuration) = Unit

    @Deprecated("Deprecated in Java")
    override fun onLowMemory() = runtime.stopAsync()

    private companion object {
        /** ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW (deprecated constant in API 34, same value). */
        const val TRIM_RUNNING_LOW = 10
    }
}
