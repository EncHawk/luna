package app.luna.chess.core.fake

import app.luna.chess.core.PlayHelp
import app.luna.chess.core.PlayHint
import app.luna.chess.core.PlayMove
import app.luna.chess.core.model.Squares
import kotlinx.coroutines.delay

class FakePlayHelp internal constructor(private val chess: FakeChessGame, private val brain: FakeBrain, private val stepMillis: Long) : PlayHelp {
    private suspend fun best(fen: String) = brain.rank(chess.view(fen).fen).first().move.also { delay(stepMillis) }
    private fun piece(fen: String, square: Int) = chess.view(fen).board[square]?.type?.name?.lowercase() ?: "piece"

    override suspend fun hint(fen: String, level: Int): PlayHint = best(fen).let { m ->
        if (level == 1) PlayHint("Your ${piece(fen, m.from)} on ${Squares.name(m.from)} could do more. Find it a better square.", listOf(m.from))
        else PlayHint("Your ${piece(fen, m.from)} on ${Squares.name(m.from)} makes the move.", listOf(m.from, m.to))
    }

    override suspend fun bestMove(fen: String): PlayMove = best(fen).let { PlayMove(it, "${it.san} puts your ${piece(fen, it.from)} on a better square.") }

    override suspend fun why(fen: String): String = best(fen).let { "${it.san} gives White's ${piece(fen, it.from)} more to do." }
}
