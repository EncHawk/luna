package app.luna.chess.engine

/**
 * `/proc/cpuinfo` checks (SPEC-ANDROID 2.2 item 4, D14). v1 ships one `ARCH=armv8-dotprod` Stockfish, which
 * dies with SIGILL on a core without the dot-product extension, so the app checks for `asimddp` before it
 * ever starts the executable.
 */
object CpuFeatures {
    const val DOTPROD = "asimddp"

    /** Feature flags per processor entry (each `Features` line), in file order. */
    fun featureLines(cpuinfo: String): List<Set<String>> =
        cpuinfo.lineSequence()
            .filter { it.substringBefore(':').trim().equals("Features", ignoreCase = true) && ':' in it }
            .map { line -> line.substringAfter(':').trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.toSet() }
            .toList()

    /** True only when every core lists `asimddp` (the process may be scheduled on any core of a big.LITTLE SoC). */
    fun supportsStockfish(cpuinfo: String): Boolean {
        val lines = featureLines(cpuinfo)
        return lines.isNotEmpty() && lines.all { DOTPROD in it }
    }
}
