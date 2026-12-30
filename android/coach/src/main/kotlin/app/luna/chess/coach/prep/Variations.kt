package app.luna.chess.coach.prep

import app.luna.chess.coach.LunaError
import app.luna.chess.coach.analysis.Score
import app.luna.chess.coach.chess.Color
import app.luna.chess.coach.chess.Position
import app.luna.chess.coach.tree.MoveTrees

/** One way on from a position. [source] is study, engine or book. */
data class PrepBranch(val source: String, val uci: List<String>, val sans: List<String>, val summary: String, val score: Score?, val namedAs: String?)

/** The ways on from [path]; [after] says where that is ("after 1.e4 e5"). */
data class BranchGroup(val path: List<String>, val after: String, val branches: List<PrepBranch>)

/** Port of server/prep/variations.ts: a bounded lookup over the book, the chapter and finished explorations; nothing is searched. */
object Variations {
    private const val POINTS = 8
    private const val MAINLINE_PLIES = 7
    private const val PER_GROUP = 5
    private const val PER_SOURCE = 2
    private const val TOTAL = 24
    private const val PLIES = 16

    const val STUDY = "study"
    const val ENGINE = "engine"
    const val BOOK = "book"

    private val VALUE = mapOf("n" to 3, "b" to 3, "r" to 5, "q" to 9)
    private val FORMATIONS = mapOf("iqp" to "isolated queen pawn", "hanging" to "hanging pawns", "carlsbad" to "Carlsbad-type structure", "maroczy" to "Maroczy bind",
        "hedgehog" to "hedgehog shell", "kid-chain" to "King's Indian pawn chain", "french-chain" to "French pawn chain")

    /** Structure and material of the position a line ends on, in a few words. */
    data class Outline(val phase: String, val queensOff: Boolean, val labels: List<String>, val imbalances: List<String>) {
        val summary: String get() = (listOf(phase.replaceFirstChar { it.uppercase() } + if (queensOff && phase != "endgame") ", queens off" else "") +
            listOfNotNull(labels.take(2).joinToString(", ").ifEmpty { null }, imbalances.firstOrNull())).joinToString(" · ")
    }

    /** [settled] is false when the line stops on a capture or a check: material is mid-exchange there and is not reported. */
    fun outline(position: Position, settled: Boolean = true): Outline {
        val counts = position.material().counts
        fun n(c: Color, type: String) = counts.getValue(c).getValue(type)
        fun name(c: Color) = if (c == Color.WHITE) "White" else "Black"
        val total = Color.entries.sumOf { c -> VALUE.entries.sumOf { (type, value) -> n(c, type) * value } }
        val queensOff = Color.entries.sumOf { n(it, "q") } == 0
        val phase = if (total <= 20 || (queensOff && total <= 26)) "endgame" else if (position.fullmoves <= 12 && total >= 52) "opening" else "middlegame"
        val labels = PrepInsights.formations(position).map { f -> "${FORMATIONS.getValue(f.id.dropLast(2))} (${name(Color.of(f.id.takeLast(1)))})" }
        val material = ArrayList<String>()
        val pairs = ArrayList<String>()
        if (settled) for (c in Color.entries) {
            val o = c.opposite
            if (n(c, "b") >= 2 && n(o, "b") < 2) pairs += "${name(c)} has the bishop pair"
            val pawns = n(c, "p") - n(o, "p")
            if (pawns >= 1) material += "${name(c)} is $pawns pawn${if (pawns > 1) "s" else ""} up"
            val minors = n(o, "b") + n(o, "n") - n(c, "b") - n(c, "n")
            if (n(c, "r") > n(o, "r") && minors > 0 && n(c, "r") - n(o, "r") - minors >= 1) material += "${name(c)} has the exchange"
        }
        return Outline(phase, queensOff, labels, material + pairs)
    }

    private class Branch(val source: String, val uci: List<String>, val sans: List<String>, val score: Score?)

    /** Follows the book move with the most names at every step, whatever the move order. */
    private fun bookLine(book: Book, position: Position, first: BookMove): Branch {
        val line = arrayListOf(first)
        var here = position.play(first.uci)
        while (line.size < PLIES) {
            val next = book.at(PrepFen.key(here.fen()))?.moves?.minWithOrNull(compareBy({ -it.names.size }, { it.uci })) ?: break
            line += next
            here = here.play(next.uci)
        }
        return Branch(BOOK, line.map { it.uci }, line.map { it.san }, null)
    }

    private fun studyLine(first: PrepNode): Branch =
        generateSequence(first) { it.children.firstOrNull() }.take(PLIES).toList().let { line -> Branch(STUDY, line.map { it.uci }, line.map { it.san }, null) }

    /** Where to look: the current move, explored positions, then a few moves of the main line. */
    fun points(chapter: Chapter, path: List<String>, explored: List<Explored>): List<List<String>> {
        val main = PrepTrees.mainContinuation(chapter.children, path).take(MAINLINE_PLIES)
        return (listOf(path) + explored.map { it.path }.filter { it.isEmpty() || PrepTrees.nodeAt(chapter.children, it) != null } + main.indices.map { path + main.take(it + 1) })
            .distinct().take(POINTS)
    }

    fun groups(chapter: Chapter, path: List<String>, book: Book, explored: List<Explored>): List<BranchGroup> {
        val searched = LinkedHashMap<String, Explored>().apply { explored.forEach { putIfAbsent(PrepFen.key(it.analysis.fen), it) } }
        val out = ArrayList<BranchGroup>()
        for (point in points(chapter, path, explored)) {
            val position = try { Explorer.positionAt(chapter.initialFen, point) } catch (_: LunaError) { continue }
            val key = PrepFen.key(position.fen())
            val children = if (point.isEmpty()) chapter.children else PrepTrees.nodeAt(chapter.children, point)?.children.orEmpty()
            val known = children.map(::studyLine) + searched[key]?.analysis?.lines.orEmpty().map { Branch(ENGINE, it.pvUci.take(PLIES), it.pvSan.take(PLIES), it.score) }
            val first = known.mapTo(HashSet()) { it.uci.first() }
            val branches = known + book.at(key)?.moves.orEmpty().filter { it.uci !in first }.map { bookLine(book, position, it) }
            // Lines that end on the same position are one: the chapter's own wins, then the engine's.
            val ends = LinkedHashMap<String, Pair<Branch, Position>>()
            for (b in branches) {
                val end = try { b.uci.fold(position) { p, uci -> p.play(uci) } } catch (_: LunaError) { continue } // a line that cannot be replayed is not shown
                ends.putIfAbsent(PrepFen.key(end.fen()), b to end)
            }
            val taken = HashMap<String, Int>()
            val kept = ends.entries.filter { (_, v) ->
                val source = v.first.source
                val used = taken.merge(source, 1, Int::plus)!!
                used <= if (source == STUDY) PER_SOURCE + 1 else PER_SOURCE
            }.take(PER_GROUP)
            if (kept.size < 2) continue
            out += BranchGroup(point, after(chapter, point), kept.map { (end, v) ->
                val (b, at) = v
                val named = book.arrivals(end).firstNotNullOfOrNull { it.ending.firstOrNull() }
                PrepBranch(b.source, b.uci, b.sans, outline(at, settled = b.sans.last().none { it in "x+#" }).summary, b.score ?: searched[end]?.analysis?.score, named?.let { "${it.name} (${it.eco})" })
            })
            if (out.sumOf { it.branches.size } >= TOTAL) break
        }
        return out
    }

    private fun after(chapter: Chapter, path: List<String>): String {
        if (path.isEmpty()) return "the starting position"
        val sans = path.indices.map { PrepTrees.nodeAt(chapter.children, path.take(it + 1))?.san ?: return "after ${path.size} moves" }
        return "after " + sans.mapIndexed { i, san ->
            val (number, white) = MoveTrees.moveNumber(chapter.initialFen, i + 1)
            if (white) "$number.$san" else if (i == 0) "$number...$san" else san
        }.joinToString(" ")
    }
}
