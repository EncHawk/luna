package app.luna.chess.services

import app.luna.chess.coach.LunaError
import app.luna.chess.coach.chess.Position
import app.luna.chess.coach.prep.Book
import app.luna.chess.coach.prep.Chapter
import app.luna.chess.coach.prep.Memory
import app.luna.chess.coach.prep.Observation
import app.luna.chess.coach.prep.PrepFlags
import app.luna.chess.coach.prep.PrepNode
import app.luna.chess.coach.prep.PrepTrees
import app.luna.chess.coach.prep.Repertoire
import app.luna.chess.core.OpenedChapter
import app.luna.chess.core.PrepChapter
import app.luna.chess.core.PrepFlag
import app.luna.chess.core.PrepMemory
import app.luna.chess.core.PrepObservation
import app.luna.chess.core.PrepTrend
import app.luna.chess.core.model.Nag
import app.luna.chess.core.model.Side
import app.luna.chess.core.tree.MoveNode
import app.luna.chess.core.tree.MoveTree
import app.luna.chess.data.store.Codes
import app.luna.chess.coach.analysis.Score as CoachScore
import app.luna.chess.core.model.Score as CoreScore

/** The chapter for the screens; its introduction is the root's comment. */
internal fun Chapter.core(): PrepChapter {
    val nodes = LinkedHashMap<Int, MoveNode>()
    val root = MoveTree.start(initialFen).node(MoveTree.ROOT)
    var next = 1
    fun build(children: List<PrepNode>, parent: Int, side: Side, number: Int): List<Int> = children.map { n ->
        val id = next++
        nodes[id] = MoveNode(id, parent, n.uci, n.san, n.fen, side, number, comment = n.comment, nags = n.nags.mapNotNullTo(LinkedHashSet(), ::shown))
        val after = build(n.children, id, side.opposite, if (side == Side.BLACK) number + 1 else number)
        nodes[id] = nodes.getValue(id).copy(children = after)
        id
    }
    val children = build(this.children, MoveTree.ROOT, root.side.opposite, root.moveNumber)
    nodes[MoveTree.ROOT] = root.copy(children = children, comment = rootComment.ifEmpty { null })
    return PrepChapter(id, studyId, title, revision, repertoire?.side(), MoveTree(initialFen, nodes, next))
}

private fun shown(nag: Int): Nag? = Nag.entries.firstOrNull { it.code == nag }

/**
 * The stored chapter with the player's edits. What the phone does not show (drawings, where a move came from, other
 * NAGs, fields of a newer version) is carried over for every move that is still at the same path; new moves are replayed.
 */
internal fun Chapter.edited(edit: PrepChapter): Chapter {
    val tree = edit.tree
    val start = if (tree.rootFen == initialFen) initialFen else Position.fromStrictFen(tree.rootFen).fen()
    var count = 0
    fun build(ids: List<Int>, old: List<PrepNode>, fen: String, ply: Int): List<PrepNode> = ids.map { id ->
        if (++count > PrepTrees.MAX_NODES || ply > PrepTrees.MAX_PLIES) throw LunaError("bad_request", "This chapter is too large to save")
        val node = tree.node(id)
        val was = old.firstOrNull { it.uci == node.uci } ?: PrepTrees.step(fen, node.uci).let { (san, after) -> PrepNode(node.uci, san, after) }
        val nags = if (was.nags.mapNotNullTo(HashSet(), ::shown) == node.nags) was.nags else (was.nags.filter { shown(it) == null } + node.nags.map { it.code }).sorted()
        was.copy(children = build(node.children, was.children, was.fen, ply + 1), comment = node.comment?.take(PrepTrees.MAX_COMMENT)?.ifEmpty { null }, nags = nags)
    }
    val children = build(tree.node(MoveTree.ROOT).children, if (start == initialFen) children else emptyList(), start, 1)
    return copy(
        title = PrepTrees.title(edit.title).ifEmpty { title }, repertoire = edit.side?.color(), initialFen = start, children = children,
        rootComment = tree.node(MoveTree.ROOT).comment.orEmpty().take(PrepTrees.MAX_COMMENT),
    )
}

private val FLAGS = mapOf(
    PrepFlags.LEFT_THEORY to PrepFlag.LEFT_THEORY, PrepFlags.DEVIATION to PrepFlag.REPERTOIRE_DEVIATION,
    PrepFlags.MISTAKE to PrepFlag.ENGINE_MISTAKE, PrepFlags.SURPRISE to PrepFlag.UNPREPARED_SURPRISE,
)

/** Phone only: whether a practised move left the repertoire of that moment. The move joins the chapter right away, so later nobody can tell. */
private const val OFF_REPERTOIRE = "offRepertoire"

/**
 * Whether the move is off the repertoire: for practice as it was then, for games as it is today. The stored flag is the
 * desktop's: it is also set where nothing is prepared at all, so every move after the end of a chapter would count.
 */
internal fun Observation.deviates(repertoire: Repertoire): Boolean =
    extra[OFF_REPERTOIRE] as? Boolean ?: (side == turn && repertoire.own(side, key).let { it.isNotEmpty() && move !in it })

internal fun Observation.practised(repertoire: Repertoire): Observation = copy(extra = extra + (OFF_REPERTOIRE to deviates(repertoire)))

/** The moves without the one at [path] and what follows it. */
internal fun List<PrepNode>.without(path: List<String>): List<PrepNode> = mapNotNull { n ->
    if (n.uci != path.first()) n else if (path.size == 1) null else n.copy(children = n.children.without(path.drop(1)))
}

private fun shownFlags(flags: Collection<String>, deviates: Boolean): Set<PrepFlag> =
    (flags - PrepFlags.DEVIATION + listOfNotNull(PrepFlags.DEVIATION.takeIf { deviates })).mapNotNullTo(LinkedHashSet()) { FLAGS[it] }

/** A finished game counts as decided for the winner. */
private fun CoachScore.shown(): CoreScore = if (mate == 0) CoreScore(null, 0, wonBy = if (winPct > 50) Side.WHITE else Side.BLACK) else core()

internal fun Observation.core(book: Book, repertoire: Repertoire): PrepObservation {
    val sans by lazy { Position.fromStrictFen(fen).legalMoves().associate { it.uci to it.san } }
    return PrepObservation(
        fen, move, san, classification?.let(Codes::classification), loss, score?.shown(), shownFlags(flags, deviates(repertoire)),
        bookMoves = book.at(key)?.moves.orEmpty().map { it.san }, preparedMoves = repertoire.prepared(side, key).mapNotNull { sans[it] }, bestSan = bestMove?.let { sans[it] },
    )
}

internal fun Memory.core(book: Book, repertoire: Repertoire, anyDeviates: Boolean, at: OpenedChapter?): PrepMemory =
    PrepMemory(last.fen, seen, errors, lastSeen, PrepTrend.valueOf(trend.uppercase()), shownFlags(flags, anyDeviates), last.core(book, repertoire), at)

/** Everything looked up in the saved chapters, worked out once until one of them changes. */
internal class PrepLibrary(val chapters: List<Chapter>) {
    val repertoire by lazy { Repertoire(chapters) }
    val positions by lazy { chapters.flatMap { it.arrivals }.groupBy { it.key } }

    /** Where to study [key]: in the chapter it was met in, else in one for the same side. */
    fun find(key: String, o: Observation): OpenedChapter? =
        chapters.sortedBy { if (it.id == o.chapterId) 0 else if (it.repertoire == o.side) 1 else 2 }.firstNotNullOfOrNull { c -> c.pathTo(key)?.let { OpenedChapter(c.id, it) } }
}
