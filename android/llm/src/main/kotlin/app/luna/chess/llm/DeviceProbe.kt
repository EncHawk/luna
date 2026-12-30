package app.luna.chess.llm

import android.app.ActivityManager
import android.content.Context
import java.io.File

/** Reads what [LunaGate] and [LlamaServer] need from the phone. */
class DeviceProbe(context: Context) {
    private val app = context.applicationContext
    private val cpuinfo: String by lazy { runCatching { File("/proc/cpuinfo").readText() }.getOrDefault("") }

    fun threads(): Int {
        val cpus = File("/sys/devices/system/cpu").listFiles { f -> CPU_DIR.matches(f.name) }.orEmpty()
        return CpuInfo.performanceCores(cpus.map { cpu ->
            runCatching { File(cpu, "cpufreq/cpuinfo_max_freq").readText().trim().toLong() }.getOrDefault(-1L)
        })
    }

    /** The llama-server build for this processor, from the installer-extracted native libraries. */
    fun executable(): File =
        File(app.applicationInfo.nativeLibraryDir, if (CpuInfo.hasI8mm(cpuinfo)) "libllama-server-i8mm.so" else "libllama-server.so")

    fun memory(): ActivityManager.MemoryInfo =
        ActivityManager.MemoryInfo().also { app.getSystemService(ActivityManager::class.java).getMemoryInfo(it) }

    fun gateInputs(modelVerified: Boolean): GateInputs {
        val memory = memory()
        return GateInputs(
            modelVerified = modelVerified,
            isLowRamDevice = app.getSystemService(ActivityManager::class.java).isLowRamDevice,
            totalMemBytes = memory.totalMem, availMemBytes = memory.availMem,
            cpuHasDotprod = CpuInfo.hasDotprod(cpuinfo),
        )
    }

    private companion object { val CPU_DIR = Regex("cpu\\d+") }
}
