package app.luna.chess.coach.parity

import app.luna.chess.coach.chess.ChessState
import app.luna.chess.coach.chess.Position
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test

/** android/parity/perft.json. Depth-5 rows are tagged slow and run with -Pluna.slow=true. */
class PerftTest {
    private val rows = Fixtures.list(Fixtures.load("perft.json")["cases"]).map { Fixtures.obj(it) }

    private fun perft(state: ChessState, depth: Int): Long {
        val moves = state.legalMoves()
        if (depth == 1) return moves.size.toLong()
        var nodes = 0L
        for (move in moves) {
            val next = state.copy()
            next.play(move)
            nodes += perft(next, depth - 1)
        }
        return nodes
    }

    private fun run(slow: Boolean) {
        val selected = rows.filter { it["slow"] == slow }
        check(selected.isNotEmpty())
        for (row in selected) {
            val fen = row["fen"] as String
            val depth = (row["depth"] as Double).toInt()
            val expected = (row["nodes"] as Double).toLong()
            // Go through the public strict reader, then count on the internal state (no SAN needed).
            val state = stateOf(Position.fromStrictFen(fen))
            assertEquals("perft ${row["name"]} depth $depth", expected, perft(state, depth))
        }
    }

    private fun stateOf(position: Position): ChessState {
        // Rebuild via the FEN to keep the Position API immutable.
        return app.luna.chess.coach.chess.Fen.read(position.fen(), loose = false).state
    }

    @Test
    fun perftUpToDepthFour() = run(slow = false)

    @Test
    fun perftDepthFiveSlow() {
        assumeTrue("set -Pluna.slow=true to run depth-5 perft", System.getProperty("luna.slow") == "true")
        run(slow = true)
    }

    /** The public API path the desktop export used for its verified rows: Position.play over legalMoves(). */
    @Test
    fun perftThroughPublicApiMatchesDesktopVerifiedRows() {
        fun publicPerft(p: Position, depth: Int): Long =
            if (depth == 1) p.legalMoves().size.toLong() else p.legalMoves().sumOf { publicPerft(p.play(it.uci), depth - 1) }
        for (row in rows.filter { it["desktopVerified"] == true }) {
            val depth = (row["depth"] as Double).toInt()
            assertEquals("public perft ${row["name"]} depth $depth", (row["nodes"] as Double).toLong(),
                publicPerft(Position.fromStrictFen(row["fen"] as String), depth))
        }
    }
}
