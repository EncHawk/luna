package app.luna.chess.coach.training

import app.luna.chess.coach.LunaError
import app.luna.chess.coach.analysis.AnalysisResult
import app.luna.chess.coach.analysis.Line
import app.luna.chess.coach.analysis.ProbeResult
import app.luna.chess.coach.analysis.Probes
import app.luna.chess.coach.chess.Move
import app.luna.chess.coach.chess.Position
import app.luna.chess.coach.facts.Evidence
import app.luna.chess.coach.facts.EvidencePacket
import java.util.UUID

/** The engine work a round needs: exact, repeatable searches. */
interface SocraticEngine {
    suspend fun analyze(fen: String, depth: Int, multipv: Int): AnalysisResult
    /** The null-move probe of the position itself. */
    suspend fun threatBefore(fen: String, analysis: AnalysisResult): ProbeResult
}

data class Guess(
    val rank: Int?,
    val loss: Double,
    val classification: String,
    val score: Int,
    val hintsUsed: Int,
    val scoreCap: Int,
    val accepted: Boolean,
    val move: Move,
    val bestMove: Move,
    val lines: List<Line>,
)

/** Port of server/training/socratic.ts: the answer stays in here until a legal guess is confirmed. */
class SocraticRounds(
    private val engine: SocraticEngine,
    private val now: () -> Long = System::currentTimeMillis,
    private val ttlMs: Long = 30 * 60_000,
    private val limit: Int = 256,
) {
    private class Round(val position: Position, var expiresAt: Long) {
        var busy = false
        var hintsUsed = 0
        var guess: String? = null
        var prepared: Pair<AnalysisResult, EvidencePacket>? = null
        var result: Guess? = null
    }

    private val rounds = HashMap<String, Round>()

    fun start(fen: String): String = synchronized(rounds) {
        rounds.values.removeAll { !it.busy && it.expiresAt <= now() }
        if (rounds.size >= limit) throw LunaError("bad_request", "Too many active Socratic rounds; wait for idle rounds to expire")
        val position = Position.fromStrictFen(fen)
        if (position.legalMoves().isEmpty()) throw LunaError("bad_request", "Choose a position with a legal move")
        UUID.randomUUID().toString().also { rounds[it] = Round(position, now() + ttlMs) }
    }

    private suspend fun <T> operate(id: String, work: suspend (Round) -> T): T {
        val round = synchronized(rounds) {
            rounds.values.removeAll { !it.busy && it.expiresAt <= now() }
            val r = rounds[id] ?: throw LunaError("not_found", "Socratic round not found or expired; start another round")
            if (r.busy) throw LunaError("bad_request", "A Socratic request is already in progress for this round")
            r.expiresAt = now() + ttlMs
            r.busy = true
            r
        }
        try { return work(round) } finally { synchronized(rounds) { round.busy = false } }
    }

    private suspend fun prepare(round: Round): Pair<AnalysisResult, EvidencePacket> = round.prepared ?: run {
        val fen = round.position.fen()
        val analysis = engine.analyze(fen, DEPTH, MULTIPV)
        val threats = Probes(engine.threatBefore(fen, analysis), ProbeResult(kind = "after", skipped = "not_requested", real = false))
        (analysis to Evidence.buildEvidencePacket(round.position, analysis, null, threats)).also { round.prepared = it }
    }

    suspend fun hint(id: String, explanationLevel: String = "intermediate"): SocraticHint = operate(id) { round ->
        if (round.guess != null) throw LunaError("bad_request", "This round already has a confirmed guess")
        if (round.hintsUsed >= 3) throw LunaError("bad_request", "All three hints have been used")
        Hints.next(prepare(round).second, round.hintsUsed + 1, explanationLevel).also { round.hintsUsed++ }
    }

    suspend fun guess(id: String, uci: String): Guess = operate(id) { round ->
        round.result?.let {
            if (it.move.uci != uci) throw LunaError("bad_request", "Your confirmed guess is locked; start another round")
            return@operate it
        }
        val move = round.position.legalMoves().firstOrNull { it.uci == uci } ?: throw LunaError("illegal_move", "Choose a legal move for this round")
        if (round.guess != null && round.guess != uci) throw LunaError("bad_request", "Your confirmed guess is locked; retry scoring that move or start another round")
        round.guess = uci
        val (analysis, packet) = prepare(round)
        val after = engine.analyze(round.position.play(uci).fen(), DEPTH, MULTIPV)
        val line = analysis.lines.firstOrNull { it.move.uci == uci }
        val best = analysis.lines.firstOrNull() ?: throw LunaError("engine_unavailable", "Engine supplied no answer for this round")
        // Known candidates are ranked by the one MultiPV search; the later search supplies the refutation.
        val scored = if (line != null) after.copy(score = line.score) else after
        val played = checkNotNull(Evidence.buildEvidencePacket(round.position, analysis, uci, packet.threats, scored).playedMove)
        Guess(
            rank = line?.rank, loss = played.loss, classification = played.classification,
            score = Hints.score(played.loss, round.hintsUsed), hintsUsed = round.hintsUsed, scoreCap = Hints.SCORE_CAPS[round.hintsUsed],
            accepted = line?.rank == 1 || played.loss <= 2, move = move, bestMove = best.move, lines = analysis.lines,
        ).also { round.result = it }
    }

    private companion object {
        const val DEPTH = 18
        const val MULTIPV = 5
    }
}
