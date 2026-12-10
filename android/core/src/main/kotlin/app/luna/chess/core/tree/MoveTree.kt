package app.luna.chess.core.tree

import app.luna.chess.core.model.Nag
import app.luna.chess.core.model.Side

data class MoveNode(
    val id: Int,
    val parent: Int?,
    val uci: String,
    val san: String,
    /** FEN after this move (the root holds the starting FEN). */
    val fen: String,
    /** Side that played this move and its full-move number, for "12." / "12..." labels. */
    val side: Side,
    val moveNumber: Int,
    val children: List<Int> = emptyList(),
    val comment: String? = null,
    val nags: Set<Nag> = emptySet(),
) {
    val label: String get() = if (side == Side.WHITE) "$moveNumber." else "$moveNumber…"
}

/**
 * Immutable analysis tree with variations. The first child of a node is its mainline continuation.
 * Node 0 is the root (the starting position). Pure Kotlin so it is unit-testable and shared by screens.
 */
data class MoveTree(val rootFen: String, val nodes: Map<Int, MoveNode>, val nextId: Int) {

    fun node(id: Int): MoveNode = nodes.getValue(id)
    fun fenAt(id: Int): String = node(id).fen
    fun parentOf(id: Int): Int? = node(id).parent

    /** Node ids from the first move to [id] (root excluded). */
    fun path(id: Int): List<Int> {
        val out = ArrayList<Int>()
        var cur: Int? = id
        while (cur != null && cur != ROOT) { out += cur; cur = node(cur).parent }
        return out.asReversed()
    }

    /** Mainline continuation after [id] (first children). */
    fun continuation(id: Int): List<Int> {
        val out = ArrayList<Int>()
        var cur = node(id)
        while (cur.children.isNotEmpty()) { cur = node(cur.children.first()); out += cur.id }
        return out
    }

    /** The line shown in the move strip: the path to [id] plus its mainline continuation. */
    fun lineThrough(id: Int): List<Int> = path(id) + continuation(id)

    val mainline: List<Int> get() = continuation(ROOT)

    fun child(parent: Int, uci: String): Int? = node(parent).children.firstOrNull { node(it).uci == uci }

    /** Alternatives to [id] at its branching point (its siblings, itself included). */
    fun siblings(id: Int): List<Int> = node(id).parent?.let { node(it).children } ?: emptyList()

    fun isMainline(id: Int): Boolean = path(id).all { n -> node(n).parent?.let { node(it).children.first() == n } ?: true }

    /** Adds a move under [parent], or returns the existing child for the same move. */
    fun add(parent: Int, uci: String, san: String, fenAfter: String): Pair<MoveTree, Int> {
        child(parent, uci)?.let { return this to it }
        val p = node(parent)
        val parts = p.fen.trim().split(Regex("\\s+"))
        val side = if (parts.getOrNull(1) == "b") Side.BLACK else Side.WHITE
        val number = parts.getOrNull(5)?.toIntOrNull() ?: 1
        val id = nextId
        val created = MoveNode(id, parent, uci, san, fenAfter, side, number)
        val updated = nodes + (id to created) + (parent to p.copy(children = p.children + id))
        return copy(nodes = updated, nextId = id + 1) to id
    }

    /** Makes the variation containing [id] the main continuation at its branching point. */
    fun promote(id: Int): MoveTree {
        val branch = path(id).lastOrNull { n -> node(n).parent?.let { node(it).children.first() != n } ?: false } ?: return this
        val parent = node(node(branch).parent!!)
        return copy(nodes = nodes + (parent.id to parent.copy(children = listOf(branch) + (parent.children - branch))))
    }

    /** Deletes [id] and everything after it. Returns the tree and the node to select (the parent). */
    fun deleteFrom(id: Int): Pair<MoveTree, Int> {
        if (id == ROOT) return copy(nodes = mapOf(ROOT to node(ROOT).copy(children = emptyList())), nextId = 1) to ROOT
        val parentId = node(id).parent!!
        val doomed = HashSet<Int>()
        fun collect(n: Int) { doomed += n; node(n).children.forEach(::collect) }
        collect(id)
        val parent = node(parentId)
        val kept = (nodes - doomed) + (parentId to parent.copy(children = parent.children - id))
        return copy(nodes = kept) to parentId
    }

    fun withComment(id: Int, comment: String): MoveTree =
        copy(nodes = nodes + (id to node(id).copy(comment = comment.trim().ifEmpty { null })))

    /** One quality NAG per move, as on the web: choosing another replaces it, choosing it again clears it. */
    fun toggleNag(id: Int, nag: Nag): MoveTree {
        val n = node(id)
        val next = if (nag in n.nags) emptySet() else setOf(nag)
        return copy(nodes = nodes + (id to n.copy(nags = next)))
    }

    /** PGN with side lines, comments and NAGs. */
    fun toPgn(headers: Map<String, String> = emptyMap(), result: String = "*"): String {
        val tokens = ArrayList<String>()
        fun moveTokens(n: MoveNode, forceNumber: Boolean): Boolean {
            if (n.side == Side.WHITE) tokens += "${n.moveNumber}." else if (forceNumber) tokens += "${n.moveNumber}..."
            tokens += n.san + n.nags.joinToString("") { " $${it.code}" }
            n.comment?.let { tokens += "{${it.replace("}", ")")}}" }
            return n.comment != null
        }
        fun emit(from: Int, startForced: Boolean) {
            var parent = from
            var force = startForced
            while (true) {
                val kids = node(parent).children
                if (kids.isEmpty()) return
                val main = node(kids.first())
                force = moveTokens(main, force)
                for (alt in kids.drop(1)) {
                    tokens += "("
                    val commented = moveTokens(node(alt), true)
                    emit(alt, commented)
                    tokens += ")"
                    force = true
                }
                parent = main.id
            }
        }
        emit(ROOT, true)
        tokens += result
        val allHeaders = LinkedHashMap(headers)
        if (rootFen != START_FEN && "FEN" !in allHeaders) { allHeaders["SetUp"] = "1"; allHeaders["FEN"] = rootFen }
        val head = allHeaders.entries.joinToString("\n") { "[${it.key} \"${it.value}\"]" }
        val body = tokens.joinToString(" ").replace("( ", "(").replace(" )", ")")
        return if (head.isEmpty()) body else "$head\n\n$body"
    }

    companion object {
        const val ROOT = 0
        const val START_FEN = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1"

        fun start(fen: String = START_FEN): MoveTree {
            val parts = fen.trim().split(Regex("\\s+"))
            // The root's "side" is the side that just moved, so the first move gets the right label.
            val toMove = if (parts.getOrNull(1) == "b") Side.BLACK else Side.WHITE
            val root = MoveNode(ROOT, null, "", "", fen, toMove.opposite, parts.getOrNull(5)?.toIntOrNull() ?: 1)
            return MoveTree(fen, mapOf(ROOT to root), 1)
        }
    }
}
