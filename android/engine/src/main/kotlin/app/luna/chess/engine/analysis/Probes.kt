package app.luna.chess.engine.analysis

import app.luna.chess.coach.LunaError
import app.luna.chess.coach.chess.Color
import app.luna.chess.coach.chess.MoveFlag
import app.luna.chess.coach.chess.Position

/**
 * Port of server/engine/probes.ts. The null-move threat probe: flip the side to move (clearing en passant,
 * keeping the clocks) and ask what the opponent would play. `before` probes the position itself, `after`
 * probes the position after [move]. Both searches run at depth 14, MultiPV 1, priority 2, exact cache identity.
 */
suspend fun nullMoveProbe(
    fen: String,
    kind: String,
    analyzer: PositionAnalyzer,
    move: String? = null,
    analysis: AnalysisResult? = null,
): ProbeResult {
    require(kind == "before" || kind == "after") { "kind must be before or after" }
    fun skip(reason: String) = ProbeResult(kind = kind, skipped = reason, real = false)
    var position = Position.fromStrictFen(fen)
    if (kind == "after") {
        if (move == null) return skip("no_move")
        position = position.play(move)
    }
    if (position.status().check) return skip(if (kind == "before") "in_check" else "move_gives_check")
    if (position.status().stalemate) return skip("terminal")
    val fields = position.fen().split(" ").toMutableList()
    fields[1] = if (position.turn == Color.WHITE) "b" else "w"
    fields[3] = "-"
    val flipped = try {
        Position.fromStrictFen(fields.joinToString(" "))
    } catch (_: LunaError) {
        return skip("illegal_flip")
    }
    val opts = AnalyzeOptions(depth = 14, multipv = 1, priority = 2, exact = true)
    val baseline = if (analysis?.fen == position.fen()) analysis else analyzer.analyze(position.fen(), opts)
    val probe = analyzer.analyze(flipped.fen(), opts)
    val line = probe.lines.firstOrNull()
    val baseScore = baseline.score
    val probeScore = probe.score
    if (line == null || baseScore == null || probeScore == null) return skip("terminal")
    val swingPct = WinProb.forSide(baseScore, position.turn).winPct - WinProb.forSide(probeScore, position.turn).winPct
    return ProbeResult(
        kind = kind,
        fen = flipped.fen(),
        threatMove = line.move,
        pvUci = line.pvUci.take(8),
        pvSan = line.pvSan.take(8),
        swingPct = swingPct,
        real = swingPct >= 10 || MoveFlag.CAPTURE in line.move.flags || MoveFlag.MATE in line.move.flags,
    )
}
