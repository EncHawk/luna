package app.luna.chess.engine

/**
 * A Stockfish NNUE file, identified by its name and full SHA-256. Stockfish names nets
 * `nn-<first 12 hex of SHA-256>.nnue`, so the name and the hash must agree.
 */
data class NetSpec(val fileName: String, val sha256: String, val sizeBytes: Long) {
    init {
        require(sha256.matches(Regex("[0-9a-f]{64}"))) { "sha256 must be 64 lowercase hex chars" }
        require(fileName == "nn-${sha256.take(12)}.nnue") { "net name $fileName does not match its SHA-256" }
        require(sizeBytes > 0) { "sizeBytes must be positive" }
    }
}

/** The pinned engine build. Must match `engine/stockfish.properties` (checked by EngineNetTest). */
object EngineNet {
    /** Stockfish dev commit (decision D4), shown on the About screen with the source offer. */
    const val SOURCE_COMMIT = "feb944e2d7a5549e46a7fa741422e2729b4be706"

    /** What `uci` must answer with as `id name`. */
    const val VERSION_ID = "Stockfish dev-20261208-feb944e2"

    /** File name of the executable in jniLibs/arm64-v8a, extracted to nativeLibraryDir at install. */
    const val EXECUTABLE = "libstockfish.so"

    /** Asset path inside the install-time asset pack `engine_net`. */
    fun assetPath(net: NetSpec = DEFAULT): String = "engine/${net.fileName}"

    val DEFAULT = NetSpec(
        fileName = "nn-6abd563d6cfa.nnue",
        sha256 = "6abd563d6cfaffd0d648c21bfd0417a90984907ea824c45cf21da6d211a708df",
        sizeBytes = 138_360_528L,
    )
}
