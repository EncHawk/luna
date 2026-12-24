package app.luna.chess.coach.tree

import app.luna.chess.coach.Constants
import app.luna.chess.coach.chess.JsText

/** A move in the analysis tree. [id] is the UCI path from the root joined with dots; children[0] is the main line. */
data class MoveNode(
    val id: String,
    val uci: String,
    val san: String,
    val fen: String,
    val comment: String? = null,
    val nags: List<Int>? = null,
    val children: List<MoveNode> = emptyList(),
)

data class HistoryEntry(val uci: String, val san: String, val fen: String)

data class MoveTree(val children: List<MoveNode> = emptyList()) {
    companion object {
        val EMPTY = MoveTree()
    }
}

data class MoveNumber(val number: Long, val white: Boolean)

/**
 * Port of shared/move-tree.ts: pure, immutable tree helpers. No chess rules live here; moves, SAN and FENs come
 * from [app.luna.chess.coach.chess.Position].
 */
object MoveTrees {
    /** Standard move-quality NAGs; only one applies to a move at a time. */
    val MOVE_NAGS = listOf(1, 2, 3, 4, 5, 6)
    private val GLYPHS = mapOf(1 to "!", 2 to "?", 3 to "!!", 4 to "??", 5 to "!?", 6 to "?!")
    val NAG_NAMES = mapOf(1 to "Good move", 2 to "Mistake", 3 to "Brilliant move", 4 to "Blunder", 5 to "Interesting move", 6 to "Dubious move")

    fun nagGlyph(nag: Int): String = GLYPHS[nag] ?: "$$nag"

    /** Deterministic node id: the UCI path from the root. */
    fun nodeId(path: List<String>): String = path.joinToString(".")

    fun nodeAt(tree: MoveTree, path: List<String>): MoveNode? {
        var children = tree.children
        var node: MoveNode? = null
        for (uci in path) {
            node = children.firstOrNull { it.uci == uci } ?: return null
            children = node.children
        }
        return node
    }

    /** The main continuation (children[0] chain) after [path], as UCI moves. */
    fun mainContinuation(tree: MoveTree, path: List<String>): List<String> {
        val out = ArrayList<String>()
        var children = if (path.isNotEmpty()) nodeAt(tree, path)?.children ?: emptyList() else tree.children
        while (children.isNotEmpty()) { out.add(children[0].uci); children = children[0].children }
        return out
    }

    /** History entries along a line of UCI moves; stops at the first move missing from the tree. */
    fun lineEntries(tree: MoveTree, line: List<String>): List<HistoryEntry> {
        val out = ArrayList<HistoryEntry>()
        var children = tree.children
        for (uci in line) {
            val node = children.firstOrNull { it.uci == uci } ?: break
            out.add(HistoryEntry(node.uci, node.san, node.fen))
            children = node.children
        }
        return out
    }

    fun isMainline(tree: MoveTree, path: List<String>): Boolean {
        var children = tree.children
        for (uci in path) {
            if (children.firstOrNull()?.uci != uci) return false
            children = children[0].children
        }
        return true
    }

    private fun updateChildren(children: List<MoveNode>, path: List<String>, change: (List<MoveNode>, Int) -> List<MoveNode>): List<MoveNode> {
        val index = children.indexOfFirst { it.uci == path[0] }
        if (index < 0) return children
        if (path.size == 1) return change(children, index)
        return children.mapIndexed { i, child ->
            if (i == index) child.copy(children = updateChildren(child.children, path.drop(1), change)) else child
        }
    }

    private fun updateNode(tree: MoveTree, path: List<String>, change: (MoveNode) -> MoveNode): MoveTree {
        if (path.isEmpty()) return tree
        return MoveTree(updateChildren(tree.children, path) { siblings, i -> siblings.mapIndexed { k, node -> if (k == i) change(node) else node } })
    }

    /** Adds the moves after [parentPath], reusing existing nodes; new moves become side lines (the main line never changes). */
    fun addLine(tree: MoveTree, parentPath: List<String>, entries: List<HistoryEntry>): MoveTree {
        fun graft(children: List<MoveNode>, prefix: List<String>, rest: List<HistoryEntry>): List<MoveNode> {
            val entry = rest.firstOrNull() ?: return children
            val tail = rest.drop(1)
            val path = prefix + entry.uci
            val index = children.indexOfFirst { it.uci == entry.uci }
            if (index >= 0) return children.mapIndexed { i, child -> if (i == index) child.copy(children = graft(child.children, path, tail)) else child }
            return children + MoveNode(nodeId(path), entry.uci, entry.san, entry.fen, children = graft(emptyList(), path, tail))
        }
        if (parentPath.isEmpty()) return MoveTree(graft(tree.children, emptyList(), entries))
        if (nodeAt(tree, parentPath) == null) return tree
        return updateNode(tree, parentPath) { node -> node.copy(children = graft(node.children, parentPath, entries)) }
    }

    fun setComment(tree: MoveTree, path: List<String>, text: String): MoveTree {
        val comment = JsText.trim(text)
        return updateNode(tree, path) { node -> node.copy(comment = comment.ifEmpty { null }) }
    }

    /** Toggles a NAG; move-quality NAGs (1–6) replace each other. */
    fun toggleNag(tree: MoveTree, path: List<String>, nag: Int): MoveTree = updateNode(tree, path) { node ->
        val current = node.nags ?: emptyList()
        fun quality(n: Int) = n in 1..6
        val nags = if (nag in current) current.filter { it != nag }
        else (current.filter { !(quality(nag) && quality(it)) } + nag).sorted()
        node.copy(nags = nags.ifEmpty { null })
    }

    fun deleteNode(tree: MoveTree, path: List<String>): MoveTree {
        if (path.isEmpty()) return tree
        return MoveTree(updateChildren(tree.children, path) { siblings, i -> siblings.filterIndexed { k, _ -> k != i } })
    }

    /** Moves the deepest side-line step on [path] one level toward the main line (first sibling). */
    fun promoteNode(tree: MoveTree, path: List<String>): MoveTree {
        var children = tree.children
        var deepest = -1
        path.forEachIndexed { depth, uci ->
            val i = children.indexOfFirst { it.uci == uci }
            if (i > 0) deepest = depth
            children = if (i >= 0) children[i].children else emptyList()
        }
        if (deepest < 0) return tree
        return MoveTree(updateChildren(tree.children, path.subList(0, deepest + 1)) { siblings, i ->
            listOf(siblings[i]) + siblings.filterIndexed { k, _ -> k != i }
        })
    }

    /** Plies played before [fen] (from its side to move and fullmove number). */
    fun startPly(fen: String): Long {
        val fields = JsText.splitSpaces(JsText.trim(fen))
        // JS: Math.max(1, Number(fields[5]) || 1); only plain digit strings are expected here.
        val parsed = fields.getOrNull(5)?.takeIf { it.isNotEmpty() && it.all { c -> c in '0'..'9' } && it.length <= 15 }?.toLong() ?: 0L
        val full = maxOf(1L, if (parsed == 0L) 1L else parsed)
        return (full - 1) * 2 + (if (fields.getOrNull(1) == "b") 1 else 0)
    }

    /** Move number and colour for the move reaching [depth] plies after the start position. */
    fun moveNumber(initialFen: String, depth: Int): MoveNumber {
        val absolute = startPly(initialFen) + depth
        return MoveNumber((absolute + 1) / 2, absolute % 2 == 1L)
    }

    private fun escapeHeader(value: String) = value.replace("\\", "\\\\").replace("\"", "\\\"")
    private fun cleanComment(text: String) = JsText.trim(JsText.collapseSpaces(text.replace("{", "").replace("}", "")))
    private val TAG_KEY = Regex("[A-Za-z0-9_]+")

    /** `Object.entries` order: canonical array-index keys ascending, then the other keys in insertion order. */
    private fun jsKeyOrder(keys: Collection<String>): List<String> {
        fun index(k: String): Long? = if (k == "0" || (k.isNotEmpty() && k[0] in '1'..'9' && k.length <= 10 && k.all { it in '0'..'9' }))
            k.toLong().takeIf { it < 4294967295L } else null
        val (numeric, other) = keys.partition { index(it) != null }
        return numeric.sortedBy { index(it) } + other
    }

    /** Serialises the tree as standard PGN with variations, comments and NAGs (`$n`), wrapped near 80 columns. */
    fun treeToPgn(tree: MoveTree, initialFen: String, headers: Map<String, String> = emptyMap()): String {
        val result = headers["Result"] ?: "*"
        val tags = mutableListOf(
            "Event" to (headers["Event"] ?: "Talking Stockfish analysis"), "Site" to (headers["Site"] ?: "?"),
            "Date" to (headers["Date"] ?: "????.??.??"), "Round" to (headers["Round"] ?: "?"),
            "White" to (headers["White"] ?: "?"), "Black" to (headers["Black"] ?: "?"), "Result" to result,
        )
        val seen = tags.map { it.first }.toSet() + setOf("SetUp", "FEN")
        for (key in jsKeyOrder(headers.keys)) if (key !in seen && TAG_KEY.matches(key)) tags.add(key to headers.getValue(key))
        if (initialFen != Constants.START_FEN) { tags.add("SetUp" to "1"); tags.add("FEN" to initialFen) }
        val tokens = ArrayList<String>()
        fun sequence(start: List<MoveNode>, startDepth: Int, numbered: Boolean) {
            var nodes = start
            var depth = startDepth
            var force = numbered
            while (nodes.isNotEmpty()) {
                val main = nodes[0]
                val (number, white) = moveNumber(initialFen, depth + 1)
                val prefix = if (white) "$number. " else if (force) "$number... " else ""
                tokens.add(prefix + main.san + (main.nags ?: emptyList()).joinToString("") { " $$it" })
                force = false
                if (main.comment != null && cleanComment(main.comment).isNotEmpty()) {
                    tokens.add("{ ${cleanComment(main.comment)} }")
                    force = true
                }
                for (alt in nodes.drop(1)) {
                    tokens.add("(")
                    sequence(listOf(alt), depth, true)
                    tokens.add(")")
                    force = true
                }
                nodes = main.children
                depth++
            }
        }
        sequence(tree.children, 0, true)
        tokens.add(result)
        // Wrap movetext near 80 columns; parentheses hug their neighbours.
        val lines = ArrayList<String>()
        var current = ""
        for (token in tokens) {
            val glue = if (current.isEmpty() || current.endsWith("(") || token == ")") "" else " "
            if (current.isNotEmpty() && (current + glue + token).length > 80) { lines.add(current); current = token } else current += glue + token
        }
        if (current.isNotEmpty()) lines.add(current)
        return tags.joinToString("\n") { (key, value) -> "[$key \"${escapeHeader(value)}\"]" } + "\n\n" + lines.joinToString("\n") + "\n"
    }
}
