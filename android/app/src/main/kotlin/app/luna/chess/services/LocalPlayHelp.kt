package app.luna.chess.services

import app.luna.chess.coach.chess.Position
import app.luna.chess.coach.luna.LunaRuntime
import app.luna.chess.coach.luna.LunaWhy
import app.luna.chess.coach.training.MoveIdeas
import app.luna.chess.coach.training.SocraticEngine
import app.luna.chess.coach.training.SquaresHint
import app.luna.chess.core.PlayHelp
import app.luna.chess.core.PlayHint
import app.luna.chess.core.PlayMove
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * Hints and moves from the Stockfish on this phone, which needs no internet and about a second at [DEPTH]. Only the
 * sentence about a move comes from [luna], the one in the cloud: the model on the phone is too slow for it.
 */
class LocalPlayHelp(
    private val engine: SocraticEngine,
    private val luna: LunaRuntime?,
    private val online: StateFlow<Boolean>,
    private val io: CoroutineDispatcher,
) : PlayHelp {
    private val lock = Mutex()
    private var latest: Pair<String, MoveIdeas>? = null

    /** One search for everything that is asked about a position. */
    private suspend fun look(fen: String): MoveIdeas = lock.withLock {
        latest?.takeIf { it.first == fen }?.second ?: run {
            val position = Position.fromStrictFen(fen)
            val analysis = engine.analyze(position.fen(), DEPTH, LINES)
            val ideas = MoveIdeas(position, analysis).let { if (it.speaks) it else MoveIdeas(position, analysis, engine.threatBefore(position.fen(), analysis)) }
            ideas.also { latest = fen to it }
        }
    }

    override suspend fun hint(fen: String, level: Int): PlayHint = withContext(io) {
        val ideas = look(fen)
        (if (level == 1) ideas.first() else ideas.second()).core()
    }

    private fun SquaresHint.core() = PlayHint(text, squares.map(::squareIndex))

    override suspend fun bestMove(fen: String): PlayMove = withContext(io) { look(fen).let { PlayMove(it.best.core(), it.reason()) } }

    override suspend fun why(fen: String): String? {
        if (luna == null || !online.value) return null
        return try {
            withContext(io) {
                coroutineScope {
                    // She may be asleep: wake her while Stockfish still looks.
                    launch { luna.ensureReady() }
                    val ideas = look(fen)
                    LunaWhy.ask(luna, ideas.best.san, ideas.all.take(2).map { it.does })
                }
            }
        } catch (_: IOException) {
            null
        }
    }

    private companion object {
        const val DEPTH = 14
        const val LINES = 3
    }
}
