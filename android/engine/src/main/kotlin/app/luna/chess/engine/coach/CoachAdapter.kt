package app.luna.chess.engine.coach

import app.luna.chess.coach.LunaError
import app.luna.chess.coach.chess.Color
import app.luna.chess.coach.chess.Position
import app.luna.chess.coach.facts.Evidence
import app.luna.chess.coach.facts.EvidencePacket
import app.luna.chess.engine.analysis.AnalysisResult
import app.luna.chess.engine.analysis.AnalyzeOptions
import app.luna.chess.engine.analysis.Analyzer
import app.luna.chess.engine.analysis.Line
import app.luna.chess.engine.analysis.ProbeResult
import app.luna.chess.engine.analysis.Score
import app.luna.chess.engine.analysis.nullMoveProbe
import app.luna.chess.coach.analysis.AnalysisResult as CoachAnalysis
import app.luna.chess.coach.analysis.Line as CoachLine
import app.luna.chess.coach.analysis.ProbeResult as CoachProbe
import app.luna.chess.coach.analysis.Probes as CoachProbes
import app.luna.chess.coach.analysis.Score as CoachScore

/**
 * Engine records → the A6 `:coach` inputs (`coach.analysis.*`), so facts, evidence packets and classification
 * take real Stockfish lines. Lives here because `:coach` stays engine-free. Moves are already `:coach` moves.
 */
object CoachAdapter {
    fun score(s: Score): CoachScore = CoachScore(cp = s.cp, mate = s.mate, winPct = s.winPct, wdl = s.wdl)

    fun line(l: Line): CoachLine = CoachLine(l.rank, l.move, score(l.score), l.depth, l.pvUci, l.pvSan)

    fun result(r: AnalysisResult): CoachAnalysis = CoachAnalysis(
        fen = r.fen, depth = r.depth, multipv = r.multipv, engine = r.engine, terminal = r.terminal,
        winner = when (r.winner) {
            "w" -> Color.WHITE
            "b" -> Color.BLACK
            else -> null
        },
        score = r.score?.let(::score), lines = r.lines.map(::line),
    )

    fun probe(p: ProbeResult): CoachProbe = CoachProbe(
        kind = p.kind, skipped = p.skipped, fen = p.fen, threatMove = p.threatMove,
        pvUci = p.pvUci, pvSan = p.pvSan, swingPct = p.swingPct, real = p.real,
    )
}

/**
 * Port of the desktop evidence handler (server/http/handlers/evidence.ts) over the phone engine: an exact root
 * analysis, the after-move analysis for a played move, both null-move probes, then [Evidence.buildEvidencePacket].
 * Evidence must be deterministic, so the engine must run with Threads 1, as on desktop.
 */
class EngineEvidence(private val analyzer: Analyzer) {
    suspend fun analysis(fen: String, depth: Int? = null, multipv: Int? = null): CoachAnalysis =
        CoachAdapter.result(analyzer.analyze(fen, AnalyzeOptions(depth = depth, multipv = multipv, exact = true)))

    suspend fun packet(fen: String, move: String? = null, depth: Int? = null, multipv: Int? = null, probes: Boolean = true): EvidencePacket {
        val position = Position.fromStrictFen(fen)
        // Validate a played move before spending engine time.
        val after = move?.let { position.play(it) }
        if (analyzer.pool.engines.any { it.options.threads != 1 }) {
            throw LunaError("bad_request", "Deterministic evidence requires Threads 1")
        }
        val opts = AnalyzeOptions(depth = depth, multipv = multipv, exact = true)
        val root = analyzer.analyze(position.fen(), opts)
        val afterAnalysis = after?.let { analyzer.analyze(it.fen(), opts) }
        val threats = if (!probes) null else CoachProbes(
            threatBefore = CoachAdapter.probe(nullMoveProbe(position.fen(), "before", analyzer, analysis = root)),
            threatAfter = CoachAdapter.probe(nullMoveProbe(position.fen(), "after", analyzer, move = move, analysis = afterAnalysis)),
        )
        return Evidence.buildEvidencePacket(
            position, CoachAdapter.result(root), move, threats, afterAnalysis?.let(CoachAdapter::result),
        )
    }
}
