package app.luna.chess.coach.prep

import app.luna.chess.coach.LunaError
import app.luna.chess.coach.WinProb
import app.luna.chess.coach.analysis.AnalysisResult
import app.luna.chess.coach.analysis.Score
import app.luna.chess.coach.chess.Position
import app.luna.chess.coach.facts.Classify
import java.util.Locale
import java.util.UUID

/** Desktop `ExploreOptions`; every field is stored, so an exploration can go on with the same bounds. */
data class ExploreOptions(
    val depth: Int = 18, val multipv: Int = 3, val movetime: Int = 500, val nodes: Int = 0, val maxPositions: Int = 8,
    val maxPlies: Int = 4, val branching: Int = 2, val totalMs: Int = 8000, val prefetch: Int = 0,
)

/** A position still to search. [heuristic] marks a natural-looking opponent try rather than an engine choice. */
data class Frontier(val path: List<String>, val ply: Int, val heuristic: Boolean = false)

/** [narration] is the desktop narrator's; the phone has none and keeps what it finds. */
data class Explored(val path: List<String>, val analysis: AnalysisResult, val insights: List<PrepInsight>, val narration: List<Any?> = emptyList())

/** Desktop `Exploration`: a bounded breadth-first search past the end of theory, complete or waiting to go on. */
data class Exploration(
    val id: String, val chapterId: String, val initialFen: String, val options: ExploreOptions,
    val frontier: List<Frontier>, val visited: List<String> = emptyList(), val results: List<Explored> = emptyList(),
    val status: String = PAUSED, val elapsedMs: Double = 0.0,
) {
    val start: List<String>? get() = results.firstOrNull()?.path ?: frontier.firstOrNull()?.path
    /** The next position to search, or null at the end. */
    val next: Frontier? get() = frontier.firstOrNull()?.takeIf { results.size < options.maxPositions }

    companion object { const val RUNNING = "running"; const val PAUSED = "paused"; const val COMPLETE = "complete" }
}

/** Port of server/prep/explore.ts without its I/O: the caller searches [Exploration.next] and hands the result to [finish]. */
object Explorer {
    private const val CRITICAL_GAP = 15
    private const val SURPRISE_GAP = 5
    private const val SWING = 5

    fun positionAt(initialFen: String, path: List<String>): Position = path.fold(Position.fromStrictFen(initialFen)) { p, uci -> p.play(uci) }

    fun start(id: String, chapter: Chapter, path: List<String>, options: ExploreOptions): Exploration {
        if (path.isNotEmpty() && PrepTrees.nodeAt(chapter.children, path) == null) throw LunaError("bad_request", "Save this move in the chapter before exploring from it")
        return Exploration(id, chapter.id, chapter.initialFen, options, listOf(Frontier(path, 0)))
    }

    /** Drops waiting positions that were already searched by another move order. */
    fun skipSeen(e: Exploration): Exploration =
        e.copy(frontier = e.frontier.dropWhile { PrepFen.key(positionAt(e.initialFen, it.path).fen()) in e.visited })

    /** Takes [Exploration.next]'s finished [analysis]: what stands out there, and where to look afterwards. */
    fun finish(e: Exploration, chapter: Chapter, analysis: AnalysisResult, book: Book, repertoire: Repertoire): Exploration {
        val item = checkNotNull(e.next)
        val position = positionAt(e.initialFen, item.path)
        val key = PrepFen.key(position.fen())
        val opponent = chapter.repertoire == position.turn.opposite
        val result = Explored(item.path, analysis, insights(e, item, position, analysis, opponent, book, repertoire.prepared(null, key)))
        val more = ArrayList(e.frontier.drop(1))
        if (item.ply < e.options.maxPlies && analysis.lines.isNotEmpty()) {
            val choices = analysis.lines.take(e.options.branching).map { it.move.uci }
            choices.mapTo(more) { Frontier(item.path + it, item.ply + 1) }
            if (opponent) PrepInsights.natural(position, choices)?.let { more += Frontier(item.path + it.uci, item.ply + 1, heuristic = true) }
        }
        return e.copy(frontier = more, visited = e.visited + key, results = e.results + result)
    }

    private fun insights(
        e: Exploration, item: Frontier, position: Position, analysis: AnalysisResult, opponent: Boolean, book: Book, prepared: Set<String>,
    ): List<PrepInsight> {
        val out = ArrayList(PrepInsights.middlegame(position))
        val key = PrepFen.key(position.fen())
        fun add(kind: String, text: String, squares: List<String> = emptyList(), source: String = "engine", at: Position = position) {
            out += PrepInsight("$kind-${UUID.randomUUID()}", kind, at.fen(), text, squares, source)
        }
        fun win(score: Score) = WinProb.forSide(score, position.turn).winPct
        fun points(value: Double) = String.format(Locale.ROOT, "%.0f", value)
        val best = analysis.lines.firstOrNull()
        if (best != null) {
            val bestSquares = listOf(best.move.from, best.move.to)
            val gap = analysis.lines.getOrNull(1)?.let { win(best.score) - win(it.score) }
            if (gap != null && gap >= CRITICAL_GAP) add("critical", "Critical moment: ${best.move.san} is ${points(gap)} points better than the next move.", bestSquares)
            if (!book.contains(key, best.move.uci)) add("novelty", "Stockfish's first choice, ${best.move.san}, is not in the opening book.", bestSquares)
            if (opponent) for (line in analysis.lines) {
                if (book.contains(key, line.move.uci) || line.move.uci in prepared || win(best.score) - win(line.score) > SURPRISE_GAP) continue
                add("surprise", "You have nothing prepared against ${line.move.san}, one of the best moves here.", listOf(line.move.from, line.move.to))
            }
        }
        if (item.path.isEmpty()) return out
        val parent = positionAt(e.initialFen, item.path.dropLast(1))
        val move = parent.legalMoves().first { it.uci == item.path.last() }
        if (item.heuristic) add("surprise", "${move.san} is a natural-looking try for the opponent.", source = "heuristic")
        val previous = e.results.firstOrNull { PrepFen.key(it.analysis.fen) == PrepFen.key(parent.fen()) }?.analysis
        if (previous?.score == null || analysis.score == null) return out
        val verdict = Classify.classifyAnalysis(previous, analysis, move, parent.turn)
        if (verdict.loss >= SWING) {
            add("evalSwing", "${move.san} gives up about ${points(verdict.loss)} points.")
            if (item.heuristic && best != null) add("trap", "${move.san} looks natural, but ${best.move.san} is a strong answer.", at = parent)
        }
        return out
    }

    /** [chapter] with the finished position and its best lines added; the player's own moves and notes stay as they are. */
    fun graft(chapter: Chapter, result: Explored, options: ExploreOptions, ply: Int): Chapter {
        var children = PrepTrees.add(chapter.children, chapter.initialFen, result.path, PrepStatus.ENGINE)
        for (line in result.analysis.lines.take(options.branching)) {
            children = PrepTrees.add(children, chapter.initialFen, result.path + line.pvUci.take(maxOf(0, options.maxPlies - ply)), PrepStatus.ENGINE)
        }
        return chapter.copy(children = children)
    }
}
