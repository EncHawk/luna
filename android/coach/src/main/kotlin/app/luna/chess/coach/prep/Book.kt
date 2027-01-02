package app.luna.chess.coach.prep

import app.luna.chess.coach.chess.Position
import app.luna.chess.coach.openings.Openings
import java.text.Normalizer
import java.util.concurrent.ConcurrentHashMap

/** A named line of the CC0 opening book. [id] is its row in the vendored file, as on the desktop. */
data class BookLine(val id: String, val eco: String, val name: String, val uci: List<String>, val sans: List<String>) {
    internal val folded by lazy { fold("$eco $name") }
}

/** A move from a book position, with the names of every line that goes through it. */
data class BookMove(val uci: String, val san: String, val names: List<String>)

data class BookEntry(val names: List<String>, val moves: List<BookMove>)

/** One way the book reaches a position. [lines] all run through it. */
class BookNode internal constructor(val uci: String, val san: String, val key: String, val parent: BookNode?) {
    val ply: Int = if (parent == null) 0 else parent.ply + 1
    internal val children = ArrayList<BookNode>()
    internal val lines = ArrayList<BookLine>()

    /** The lines that end exactly here. */
    val ending: List<BookLine> get() = lines.filter { it.uci.size == ply }
    val path: List<String> get() = walk { it.uci }
    val sans: List<String> get() = walk { it.san }

    private fun walk(of: (BookNode) -> String): List<String> =
        generateSequence(this) { it.parent }.takeWhile { it.parent != null }.map(of).toList().asReversed()
}

/**
 * Port of server/prep/theory.ts and `parseOpeningLines`: the book as a tree, looked up by position, so other move
 * orders are found too. What a position offers is worked out when it is asked for, which keeps opening the book cheap.
 */
class Book private constructor(val lines: List<BookLine>, private val nodes: List<BookNode>) {
    private val arrivals: Map<String, List<BookNode>> = nodes.groupByTo(LinkedHashMap(nodes.size * 2)) { it.key }
    private val entries = ConcurrentHashMap<String, BookEntry>()
    private val byId by lazy { lines.associateBy { it.id } }

    val positions: Int get() = arrivals.size

    fun line(id: String): BookLine? = byId[id]

    /** Every book move order that reaches [key]; none for the starting position. */
    fun arrivals(key: String): List<BookNode> = arrivals[key].orEmpty().filter { it.parent != null }

    fun at(key: String): BookEntry? {
        val here = arrivals[key] ?: return null
        return entries.getOrPut(key) {
            val moves = LinkedHashMap<String, Pair<String, LinkedHashSet<String>>>()
            for (node in here) for (child in node.children) {
                child.lines.mapTo(moves.getOrPut(child.uci) { child.san to LinkedHashSet() }.second) { it.name }
            }
            BookEntry(here.flatMap { it.ending }.map { it.name }.distinct(), moves.map { (uci, m) -> BookMove(uci, m.first, m.second.toList()) })
        }
    }

    fun contains(key: String, uci: String): Boolean = arrivals[key].orEmpty().any { node -> node.children.any { it.uci == uci } }

    /** Lines whose code and name have every word of [query]; accents don't matter ("Grunfeld", "Reti"). */
    fun search(query: String, limit: Int): List<BookLine> {
        val words = fold(query).split(SPACES).filter { it.isNotEmpty() }
        if (words.isEmpty()) return emptyList()
        return lines.asSequence().filter { line -> words.all { it in line.folded } }.take(limit).toList()
    }

    /** The compact bundled form: every node in reading order with its depth, then the names with the node they end on. */
    fun write(): String = buildString {
        append(HEADER).append('\n')
        for (n in nodes) append(n.ply).append('\t').append(n.uci).append('\t').append(n.san).append('\t').append(n.key).append('\n')
        append('\n')
        val index = HashMap<BookLine, Int>()
        nodes.forEachIndexed { i, n -> n.ending.forEach { index[it] = i } }
        for (l in lines) append(l.id).append('\t').append(l.eco).append('\t').append(l.name).append('\t').append(index.getValue(l)).append('\n')
    }

    companion object {
        const val BUNDLED_RESOURCE = "/app/luna/chess/coach/openings/openings-book.tsv"
        private const val HEADER = "depth\tuci\tsan\tkey"
        private val MARKS = Regex("[+#!?]+$")
        private val MOVE_NUMBER = Regex("^\\d+\\.+")
        private val ECO = Regex("[A-E]\\d{2}")

        /** The shipped book. Reading it takes a moment the first time, so touch it off the main thread. */
        val bundled: Book by lazy {
            read(checkNotNull(Book::class.java.getResourceAsStream(BUNDLED_RESOURCE)) { "The opening book is missing from this build" }
                .use { it.readBytes().toString(Charsets.UTF_8) })
        }

        fun read(text: String): Book {
            val rows = text.split('\n')
            require(rows.first() == HEADER) { "Not an opening book" }
            val end = rows.indexOf("")
            val nodes = ArrayList<BookNode>(end)
            val open = ArrayList<BookNode>()
            for (i in 1 until end) {
                val (depth, uci, san, key) = rows[i].split('\t')
                val ply = depth.toInt()
                while (open.size > ply) open.removeAt(open.size - 1)
                nodes += BookNode(uci, san, key, open.lastOrNull()).also { it.parent?.children?.add(it); open += it }
            }
            val lines = ArrayList<BookLine>()
            for (i in end + 1 until rows.size) {
                if (rows[i].isEmpty()) continue
                val (id, eco, name, at) = rows[i].split('\t')
                val node = nodes[at.toInt()]
                lines += BookLine(id, eco, name, node.path, node.sans).also { through(node, it) }
            }
            return Book(lines, nodes)
        }

        private fun through(node: BookNode, line: BookLine) { for (n in generateSequence(node) { it.parent }) n.lines += line }

        /** Replays the vendored `eco name pgn` file (desktop `parseOpeningLines` and `openingTree`); slow, for the build step and tests. */
        fun parse(tsv: String): Book {
            val rows = tsv.split(Regex("\\r?\\n"))
            val columns = rows[0].split('\t').map { it.trim().lowercase() }
            val (eco, name, pgn) = listOf("eco", "name", "pgn").map(columns::indexOf)
            val start = Position.start()
            val root = BookNode("", "", PrepFen.key(start.fen()), null)
            val positions = hashMapOf(root to start)
            val lines = ArrayList<BookLine>()
            if (minOf(eco, name, pgn) >= 0) rows.drop(1).forEachIndexed { index, row ->
                val fields = row.split('\t')
                if (fields.size <= maxOf(eco, name, pgn) || fields[name].isEmpty() || !ECO.matches(fields[eco])) return@forEachIndexed
                val sans = fields[pgn].split(SPACES).map { it.replace(MOVE_NUMBER, "") }.filter { it.isNotEmpty() }
                if (sans.isEmpty()) return@forEachIndexed
                var position = start
                val moves = sans.map { san ->
                    val move = position.legalMoves().firstOrNull { it.san.replace(MARKS, "") == san.replace(MARKS, "") } ?: return@forEachIndexed
                    position = position.play(move.uci)
                    move
                }
                var node = root
                for (move in moves) node = node.children.firstOrNull { it.uci == move.uci } ?: positions.getValue(node).play(move.uci).let { after ->
                    BookNode(move.uci, move.san, PrepFen.key(after.fen()), node).also { node.children += it; positions[it] = after }
                }
                lines += BookLine(index.toString(), fields[eco], fields[name], node.path, node.sans).also { through(node, it) }
            }
            val nodes = ArrayList<BookNode>()
            fun visit(node: BookNode) { nodes += node; node.children.forEach(::visit) }
            visit(root)
            return Book(lines, nodes)
        }
    }
}

private val SPACES = Regex("\\s+")
private val ACCENTS = Regex("\\p{Mn}+")

/** Lower case without accents. */
internal fun fold(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFD).replace(ACCENTS, "").lowercase()

object PrepFen {
    /** What makes two positions the same: everything but the move counters (desktop `prepFen`). */
    fun key(fen: String): String = Openings.key(fen)

    /** [key] for a FEN from anywhere: an en passant square that no pawn can use is dropped (desktop `positionKey`). */
    fun normalized(fen: String): String {
        val fields = fen.trim().split(' ')
        if (fields.getOrElse(3) { "-" } == "-") return key(fen.trim())
        return key(runCatching { Position.fromFen(fen).fen() }.getOrDefault(fen.trim()))
    }
}
