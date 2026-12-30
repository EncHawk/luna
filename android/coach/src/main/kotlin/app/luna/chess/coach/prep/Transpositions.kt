package app.luna.chess.coach.prep

import app.luna.chess.coach.Constants
import app.luna.chess.coach.LunaError
import app.luna.chess.coach.chess.Position

/** A position to look up: where it is in the chapter, and how that place matters (current, endpoint, explored). */
data class SharedQuery(val where: String, val path: List<String>)

/** A position of the chapter that is also reached another way (desktop `SharedPositionHit`). */
data class SharedHit(
    val fen: String,
    /** other-opening, other-chapter or move-order. */
    val kind: String,
    val where: String,
    val name: String,
    val uci: List<String>,
    val sans: List<String>,
    /** A chapter that already has the position by another road, maybe this one. */
    val covered: Arrival?,
    /** Book or study moves from here that the chapter does not have. */
    val newMoves: List<BookMove>,
)

/** Port of server/prep/transpositions.ts: a lookup by position over the book and the saved chapters. */
object Transpositions {
    private const val MAX_LEAVES = 40
    private const val MAX_NEW_MOVES = 8
    private const val MAX_HITS = 24
    private val WHERE = listOf("current", "endpoint", "explored")
    private val KINDS = listOf("other-opening", "other-chapter", "move-order")

    /** The current move, the ends of the chapter's lines, and explored positions. */
    fun queries(chapter: Chapter, path: List<String>, explored: List<Explored>): List<SharedQuery> =
        listOfNotNull(path.takeIf { it.isNotEmpty() }?.let { SharedQuery(WHERE[0], it) }) +
            chapter.arrivals.asSequence().filter { it.node.children.isEmpty() }.take(MAX_LEAVES).map { SharedQuery(WHERE[1], it.path) } +
            explored.map { it.path }.filter { it.isNotEmpty() }.distinct().map { SharedQuery(WHERE[2], it) }

    private fun family(name: String) = name.substringBefore(':').trim()

    /** [index] holds every chapter's positions, [chapter]'s included. */
    fun find(book: Book, chapter: Chapter, index: Map<String, List<Arrival>>, queries: List<SharedQuery>): List<SharedHit> {
        val startKey = PrepFen.key(chapter.initialFen)
        val fromStart = startKey == PrepFen.key(Constants.START_FEN)
        val fens = HashMap<List<String>, List<String>?>()
        /** The positions along [path], or null when it cannot be played. */
        fun walk(path: List<String>) = fens.getOrPut(path) {
            try {
                var position: Position? = null
                var children = chapter.children
                var fen = chapter.initialFen
                path.map { uci ->
                    val node = children.firstOrNull { it.uci == uci }
                    if (node == null) position = (position ?: Position.fromStrictFen(fen)).play(uci)
                    children = node?.children.orEmpty()
                    fen = node?.fen ?: position!!.fen()
                    fen
                }
            } catch (_: LunaError) { null }
        }
        val hits = LinkedHashMap<String, Pair<Int, SharedHit>>()
        for (query in queries) {
            val fen = walk(query.path)?.lastOrNull() ?: continue
            val key = PrepFen.key(fen)
            val opening = if (fromStart) walk(query.path)!!.asReversed().firstNotNullOfOrNull { book.at(PrepFen.key(it))?.names?.firstOrNull() } else null
            val mine = index[key].orEmpty()
            val covering = mine.firstOrNull { it.chapter.id != chapter.id || it.path != query.path }
            val known = mine.filter { it.chapter.id == chapter.id }.flatMapTo(HashSet()) { a -> a.node.children.map { it.uci } }
            val fresh = (book.at(key)?.moves.orEmpty().map { it.copy(names = it.names.take(3)) } +
                mine.filter { it.chapter.id != chapter.id }.flatMap { a -> a.node.children.map { BookMove(it.uci, it.san, listOf(a.chapter.title)) } })
                .filter { it.uci !in known }.distinctBy { it.uci }.take(MAX_NEW_MOVES)
            // One entry per position and move order: the book's name wins, and what is nearer to the player comes first.
            fun add(kind: String, inBook: Boolean, name: String, uci: List<String>, sans: List<String>) {
                val rank = (if (inBook) 0 else 10) + WHERE.indexOf(query.where)
                val id = "$key|${uci.joinToString(" ")}"
                if (rank < (hits[id]?.first ?: Int.MAX_VALUE)) hits[id] = rank to SharedHit(fen, kind, query.where, name, uci, sans, covering, fresh)
            }
            for (arrival in book.arrivals(key)) {
                val uci = arrival.path
                if (uci == query.path) continue
                val line = arrival.ending.firstOrNull() ?: arrival.lines.minByOrNull { it.uci.size } ?: continue
                val other = opening != null && arrival.lines.none { family(it.name) == family(opening) }
                add(if (other) KINDS[0] else KINDS[2], true, line.name, uci, arrival.sans)
            }
            for (a in mine) {
                if (a.path == query.path) continue
                // A chapter of the same name from the same start is this one for the other side, not another opening.
                if (a.chapter.id != chapter.id && a.chapter.title == chapter.title && PrepFen.key(a.chapter.initialFen) == startKey) continue
                add(if (a.chapter.id == chapter.id) KINDS[2] else KINDS[1], false, a.chapter.title, a.path, a.sans)
            }
        }
        return hits.values.map { it.second }
            .sortedWith(compareBy({ KINDS.indexOf(it.kind) }, { it.newMoves.isEmpty() }, { WHERE.indexOf(it.where) }, { it.uci.size })).take(MAX_HITS)
    }
}
