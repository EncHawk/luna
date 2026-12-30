package app.luna.chess.ui.analyze

import app.luna.chess.core.model.Line
import app.luna.chess.core.model.PositionView
import app.luna.chess.core.model.Score
import app.luna.chess.core.model.Side

/** What the engine last said about a position, finished or not. */
data class KnownAnalysis(val lines: List<Line>, val depth: Int, val multiPv: Int)

/** Port of web/state/analysisMemory.ts: positions already looked at never start again from depth 0. */
class AnalysisMemory(private val limit: Int = 500) {
    private val known = LinkedHashMap<String, KnownAnalysis>()

    fun recall(fen: String): KnownAnalysis? = known[fen]

    /** Keeps the deepest (then widest) answer, including searches cut short by the next move. */
    fun remember(fen: String, next: KnownAnalysis) {
        if (next.lines.isEmpty()) return
        val old = known[fen]
        if (old != null && (old.depth > next.depth || old.depth == next.depth && old.multiPv > next.multiPv)) return
        known.remove(fen)
        known[fen] = next
        if (known.size > limit) known.remove(known.keys.first())
    }

    companion object {
        /** A played move the engine had already looked at: the rest of that line, one ply shallower, starts the new position. */
        fun carry(parent: KnownAnalysis?, uci: String, view: PositionView): KnownAnalysis? {
            val line = parent?.lines?.firstOrNull { it.pvUci.firstOrNull() == uci } ?: return null
            val move = view.legalMoves.firstOrNull { it.uci == line.pvUci.getOrNull(1) } ?: return null
            if (line.depth < 2) return null
            val depth = line.depth - 1
            return KnownAnalysis(listOf(Line(1, move, after(line.score, view.turn.opposite), depth, line.pvSan.drop(1), line.pvUci.drop(1))), depth, 1)
        }

        /** Only a mate the mover is giving gets one move closer. */
        private fun after(score: Score, mover: Side): Score {
            val mate = score.mate ?: return score
            return when {
                mate > 0 && mover == Side.WHITE -> score.copy(mate = mate - 1)
                mate < 0 && mover == Side.BLACK -> score.copy(mate = mate + 1)
                else -> score
            }
        }

        /** While a new search is still shallower than what is known, the known lines stay and only missing ones are filled in. */
        fun merge(shown: KnownAnalysis?, depth: Int, lines: List<Line>, multiPv: Int): Pair<Int, List<Line>> {
            if (shown == null || depth >= shown.depth) return depth to lines
            val extra = lines.filter { l -> shown.lines.none { it.move.uci == l.move.uci } }
            return shown.depth to (shown.lines + extra).take(multiPv).mapIndexed { i, l -> l.copy(rank = i + 1) }
        }
    }
}
