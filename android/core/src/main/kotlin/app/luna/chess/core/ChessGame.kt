package app.luna.chess.core

import app.luna.chess.core.model.Opening
import app.luna.chess.core.model.PositionView

/**
 * Chess rules provider. Screens never compute legality themselves: every legal move, SAN, status and
 * material count comes from here (the web app gets the same facts from PositionView over HTTP).
 * A later worker may back this with the native Stockfish core; the fake is a small pure-Kotlin generator.
 */
interface ChessGame {
    val startFen: String

    /** Full view of a FEN. Throws [IllegalArgumentException] for a FEN that [parseFen] would reject. */
    fun view(fen: String): PositionView

    /** Plays a UCI move. Returns null when the move is illegal. The result has [PositionView.lastMove] set. */
    fun play(fen: String, uci: String): PositionView?

    /** Validates user input ("startpos", a FEN, or a bare piece placement) and repairs what it safely can. */
    fun parseFen(input: String): FenResult

    /** Parses one PGN game's headers and mainline (side lines and comments are skipped). */
    fun parsePgn(pgn: String): PgnResult

    /** Opening name for a mainline of SAN moves from the start position, or null when unknown. */
    fun opening(sanLine: List<String>): Opening?
}

sealed interface FenResult {
    data class Ok(val fen: String, val warnings: List<String> = emptyList()) : FenResult
    data class Error(val message: String) : FenResult
}

data class PgnMove(val uci: String, val san: String, val fenAfter: String)

sealed interface PgnResult {
    data class Ok(val headers: Map<String, String>, val initialFen: String, val moves: List<PgnMove>) : PgnResult
    data class Error(val message: String) : PgnResult
}
