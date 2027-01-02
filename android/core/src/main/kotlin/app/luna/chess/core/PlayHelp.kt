package app.luna.chess.core

import app.luna.chess.core.model.Move

/** Help during a game in Play. It has to come fast, and everything it says is checked on the board. */
interface PlayHelp {
    /** [level] 1 is the idea and where to look; 2 is the piece and two squares, one of them right. */
    suspend fun hint(fen: String, level: Int): PlayHint

    suspend fun bestMove(fen: String): PlayMove

    /** Why [bestMove] is best, in one short sentence of Luna's. Null when she cannot be reached or what she said is not right. */
    suspend fun why(fen: String): String?

    companion object {
        /** For each game. */
        const val HINTS = 6
        const val MOVES = 3
        /** For each position. */
        const val LEVELS = 2
    }
}

data class PlayHint(val text: String, val squares: List<Int>)

/** [reason] is written by code, for when Luna is not there or not awake yet. */
data class PlayMove(val move: Move, val reason: String)
