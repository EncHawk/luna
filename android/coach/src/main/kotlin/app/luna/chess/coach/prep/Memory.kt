package app.luna.chess.coach.prep

import app.luna.chess.coach.WinProb
import app.luna.chess.coach.analysis.AnalysisResult
import app.luna.chess.coach.analysis.Score
import app.luna.chess.coach.chess.Color
import app.luna.chess.coach.chess.Position
import app.luna.chess.coach.facts.Classify

/** The desktop's flags on a remembered move. */
object PrepFlags {
    const val LEFT_THEORY = "leftTheory"
    const val DEVIATION = "repertoireDeviation"
    const val MISTAKE = "engineMistake"
    const val SURPRISE = "unpreparedSurprise"
}

/** A remembered move from practice or a game (desktop `PrepObservation`). [classification] is null until Stockfish has judged it. */
data class Observation(
    val id: String,
    val chapterId: String?,
    val fen: String,
    val move: String,
    val san: String,
    val source: String,
    /** The player's side; null when the chapter has none. */
    val side: Color?,
    val sourceId: String,
    val classification: String? = null,
    val loss: Double? = null,
    val flags: List<String> = emptyList(),
    val book: Boolean = false,
    val repertoire: Boolean = false,
    val createdAt: Long = 0,
    val bestMove: String? = null,
    val accepted: List<String>? = null,
    val depth: Int? = null,
    /** Phone only: the score after the move. The desktop passes it through. */
    val score: Score? = null,
    val extra: Map<String, Any?> = emptyMap(),
) {
    val key: String get() = PrepFen.key(fen)
    val turn: Color get() = if (fen.split(' ')[1] == "b") Color.BLACK else Color.WHITE

    companion object { const val PRACTICE = "practice"; const val GAME = "game" }
}

/** What is remembered about one position (desktop `PrepMemory`). */
data class Memory(val seen: Int, val errors: Int, val lastSeen: Long, val trend: String, val flags: Set<String>, val last: Observation)

/** Port of server/prep/memory.ts and the summary in server/db/repos/prep-memory.ts. */
object Memories {
    private const val ACCEPTED_GAP = 2
    private const val TREND_GAP = 0.5

    /** Compares a legal move with the book and the repertoire. Stockfish's verdict is added by [assess]. */
    fun observe(id: String, chapterId: String?, fen: String, uci: String, side: Color?, book: Book, repertoire: Repertoire, source: String, sourceId: String, now: Long): Observation {
        val position = Position.fromStrictFen(fen)
        val (san, _) = PrepTrees.step(fen, uci)
        val key = PrepFen.key(position.fen())
        val inBook = book.contains(key, uci)
        val own = uci in repertoire.own(side, key)
        val flags = ArrayList<String>()
        if (book.at(key) != null && !inBook) flags += PrepFlags.LEFT_THEORY
        if (side == position.turn && !own) flags += PrepFlags.DEVIATION
        if (side == position.turn.opposite && !inBook && uci !in repertoire.prepared(side, key)) flags += PrepFlags.SURPRISE
        return Observation(id, chapterId, position.fen(), uci, san, source, side, sourceId, flags = flags, book = inBook, repertoire = own, createdAt = now)
    }

    /** Adds the verdict from searches [before] and [after] the move. An opponent's bad move is not the player's mistake. */
    fun assess(o: Observation, before: AnalysisResult, after: AnalysisResult): Observation {
        val position = Position.fromStrictFen(o.fen)
        val verdict = Classify.classifyAnalysis(before, after, position.legalMoves().first { it.uci == o.move }, position.turn)
        val mistake = (o.side == null || o.side == position.turn) && verdict.classification in setOf("mistake", "blunder")
        val best = before.lines.firstOrNull()
        fun win(score: Score) = WinProb.forSide(score, position.turn).winPct
        return o.copy(
            classification = verdict.classification, loss = verdict.loss, flags = o.flags - PrepFlags.MISTAKE + listOfNotNull(PrepFlags.MISTAKE.takeIf { mistake }),
            bestMove = best?.move?.uci ?: o.bestMove, accepted = best?.let { b -> before.lines.filter { win(b.score) - win(it.score) <= ACCEPTED_GAP }.map { it.move.uci } } ?: o.accepted,
            depth = if (best != null) before.depth else o.depth, score = after.score,
        )
    }

    /** [seen] is newest first. [isError] decides which moves count against the position. */
    fun summarize(seen: List<Observation>, isError: (Observation) -> Boolean): Memory {
        val losses = seen.mapNotNull { it.loss }
        val (recent, previous) = losses.getOrNull(0) to losses.getOrNull(1)
        val trend = when {
            recent == null || previous == null -> "unknown"
            recent < previous - TREND_GAP -> "improving"
            recent > previous + TREND_GAP -> "worsening"
            else -> "steady"
        }
        return Memory(seen.size, seen.count(isError), seen.maxOf { it.createdAt }, trend, seen.flatMapTo(LinkedHashSet()) { it.flags }, seen.firstOrNull { it.bestMove != null } ?: seen.first())
    }
}
