package app.luna.chess.coach

/** Port of shared/constants.ts (Maia ratings are dropped on Android). */
object Constants {
    const val START_FEN = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1"
    val PIECE_VALUES: Map<String, Int> = mapOf("p" to 1, "n" to 3, "b" to 3, "r" to 5, "q" to 9, "k" to 0)
    const val MAX_SAFE_INTEGER = 9007199254740991L
}
