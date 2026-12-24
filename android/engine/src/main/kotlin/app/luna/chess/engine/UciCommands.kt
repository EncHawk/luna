package app.luna.chess.engine

import java.io.File

/** Fixed UCI lines the app writes for engine setup (spec 2.2 items 6 and 7). */
object UciCommands {
    /**
     * Points Stockfish at the installed net. The path comes from our code (never from user text) and is
     * refused if it is relative or could break out of a single UCI line.
     */
    fun evalFile(netFile: File): String {
        val path = netFile.path
        require(netFile.isAbsolute && path.none { it == '\n' || it == '\r' }) { "unsafe EvalFile path: $path" }
        return "setoption name EvalFile value $path"
    }
}
