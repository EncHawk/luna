package app.luna.chess.coach.prep

import app.luna.chess.coach.LunaError
import app.luna.chess.coach.chess.Color
import app.luna.chess.coach.chess.JsText
import app.luna.chess.coach.chess.Position
import app.luna.chess.coach.pgn.Pgn
import app.luna.chess.coach.pgn.PgnNode
import app.luna.chess.coach.pgn.PgnParser
import app.luna.chess.coach.pgn.PgnTrees
import app.luna.chess.coach.tree.MoveNode
import app.luna.chess.coach.tree.MoveTree
import app.luna.chess.coach.tree.MoveTrees

/** An arrow, or a circle when both squares are the same. [brush] is green, red, blue or yellow. */
data class PrepShape(val from: String, val to: String, val brush: String)

/** Where a chapter's move came from (desktop `prepStatus`); a move without one was put there by the player. */
object PrepStatus {
    const val THEORY = "theory"
    const val ENGINE = "engine"
    const val PRACTICE = "practice"
    const val REPERTOIRE = "repertoire"
    const val TRANSPOSITION = "transposition"
}

/** A chapter move (desktop `MoveNode` with its study fields). [extra] keeps fields this version does not know. */
data class PrepNode(
    val uci: String,
    val san: String,
    val fen: String,
    val children: List<PrepNode> = emptyList(),
    val comment: String? = null,
    val nags: List<Int> = emptyList(),
    val status: String? = null,
    val shapes: List<PrepShape>? = null,
    val extra: Map<String, Any?> = emptyMap(),
)

/** A place in a chapter, for looking positions up. */
class Arrival(val chapter: Chapter, val path: List<String>, val sans: List<String>, val key: String, val node: PrepNode)

/** Desktop `Chapter`. Immutable, so what is worked out from it is kept with it. */
data class Chapter(
    val id: String,
    val studyId: String,
    val title: String,
    /** Whose repertoire it is; null for a study of both sides. */
    val repertoire: Color?,
    val initialFen: String,
    val children: List<PrepNode> = emptyList(),
    val revision: Int = 0,
    val headers: Map<String, String> = emptyMap(),
    val rootComment: String = "",
    val rootShapes: List<PrepShape> = emptyList(),
    val extra: Map<String, Any?> = emptyMap(),
) {
    /** Every move of the chapter in reading order. */
    val arrivals: List<Arrival> by lazy {
        val out = ArrayList<Arrival>()
        fun visit(nodes: List<PrepNode>, path: List<String>, sans: List<String>) {
            for (n in nodes) Arrival(this, path + n.uci, sans + n.san, PrepFen.key(n.fen), n).also { out += it; visit(n.children, it.path, it.sans) }
        }
        visit(children, emptyList(), emptyList())
        out
    }

    private val paths by lazy {
        HashMap<String, List<String>>().also { m -> m[PrepFen.key(initialFen)] = emptyList(); arrivals.forEach { m.putIfAbsent(it.key, it.path) } }
    }

    /** The first place in the chapter with the position [key] (desktop `findChapterPosition`). */
    fun pathTo(key: String): List<String>? = paths[key]
}

object PrepTrees {
    const val MAX_NODES = PgnTrees.Limits.NODES
    const val MAX_PLIES = PgnTrees.Limits.DEPTH
    const val MAX_COMMENT = 4000
    private const val MAX_TITLE = 180
    private const val MAX_SHAPES = 64

    fun title(text: String): String = text.trim().take(MAX_TITLE)

    fun nodeAt(children: List<PrepNode>, path: List<String>): PrepNode? {
        var here = children
        var node: PrepNode? = null
        for (uci in path) { node = here.firstOrNull { it.uci == uci } ?: return null; here = node.children }
        return node
    }

    /** The first-child chain after [path], as UCI moves. */
    fun mainContinuation(children: List<PrepNode>, path: List<String>): List<String> {
        val first = (if (path.isEmpty()) children else nodeAt(children, path)?.children.orEmpty()).firstOrNull()
        return generateSequence(first) { it.children.firstOrNull() }.map { it.uci }.toList()
    }

    /** The SAN of [uci] and the position after it; throws `illegal_move`. */
    fun step(fen: String, uci: String): Pair<String, String> {
        val position = Position.fromStrictFen(fen)
        val move = position.legalMoves().firstOrNull { it.uci == uci } ?: throw LunaError("illegal_move", "Illegal move $uci")
        return move.san to position.play(uci).fen()
    }

    /**
     * Adds [moves] played from [fen], where [children] start. Moves already there keep everything they have, and the
     * main line never changes; new moves are checked and get [status] (desktop `addLine` and `tagNewNodes`).
     */
    fun add(children: List<PrepNode>, fen: String, moves: List<String>, status: String? = null): List<PrepNode> {
        val uci = moves.firstOrNull() ?: return children
        val rest = moves.subList(1, moves.size)
        val at = children.indexOfFirst { it.uci == uci }
        if (at >= 0) return children.mapIndexed { i, n -> if (i == at) n.copy(children = add(n.children, n.fen, rest, status)) else n }
        val (san, after) = step(fen, uci)
        return children + PrepNode(uci, san, after, add(emptyList(), after, rest, status), status = status)
    }

    // ---- PGN ----

    private val COLOURS = mapOf('G' to "green", 'R' to "red", 'B' to "blue", 'Y' to "yellow")
    private val SHAPES = Regex("\\[%c(al|sl)\\s+([^\\]]+)]")
    private val SHAPE = Regex("([GRBY])([a-h][1-8])([a-h][1-8])?")
    private val STATUS = Regex("\\[%prep (theory|engine|practice|repertoire|transposition)]")

    fun shapes(comment: String): List<PrepShape> = SHAPES.findAll(comment).flatMap { m ->
        val arrows = m.groupValues[1] == "al"
        m.groupValues[2].split(',').mapNotNull { SHAPE.matchEntire(it.trim()) }.filter { it.groupValues[3].isNotEmpty() == arrows }
            .map { PrepShape(it.groupValues[2], it.groupValues[3].ifEmpty { it.groupValues[2] }, COLOURS.getValue(it.groupValues[1][0])) }
    }.distinct().take(MAX_SHAPES).toList()

    fun shapesPgn(shapes: List<PrepShape>): String {
        val (circles, arrows) = shapes.partition { it.from == it.to }
        fun code(s: PrepShape) = COLOURS.entries.firstOrNull { it.value == s.brush }?.key ?: 'G'
        return listOfNotNull(
            arrows.takeIf { it.isNotEmpty() }?.joinToString(",", "[%cal ", "]") { "${code(it)}${it.from}${it.to}" },
            circles.takeIf { it.isNotEmpty() }?.joinToString(",", "[%csl ", "]") { "${code(it)}${it.from}" },
        ).joinToString(" ")
    }

    private fun clean(text: String) = JsText.trim(JsText.collapseSpaces(text.replace("{", "").replace("}", "")))
    private fun words(vararg parts: String) = parts.filter { it.isNotEmpty() }.joinToString(" ")

    /** The chapter as PGN with variations, comments, NAGs and drawings, which [importPgn] and the desktop read back. */
    fun toPgn(chapter: Chapter, studyTitle: String): String {
        fun plain(n: PrepNode): MoveNode = MoveNode("", n.uci, n.san, n.fen,
            words(clean(n.comment.orEmpty()), shapesPgn(n.shapes.orEmpty()), n.status?.let { "[%prep $it]" }.orEmpty()).ifEmpty { null }, n.nags, n.children.map(::plain))
        val headers = chapter.headers + ("Event" to studyTitle) + ("ChapterName" to chapter.title) +
            (chapter.repertoire?.let { mapOf("Repertoire" to it.code) }.orEmpty())
        val pgn = MoveTrees.treeToPgn(MoveTree(chapter.children.map(::plain)), chapter.initialFen, headers)
        val intro = words(clean(chapter.rootComment), shapesPgn(chapter.rootShapes))
        if (intro.isEmpty()) return pgn
        val moves = pgn.indexOf("\n\n") + 2
        return pgn.substring(0, moves) + "{ $intro }\n" + pgn.substring(moves)
    }

    /** Every game of [pgn] as a chapter of [studyId] (desktop `importChapters`); each move of each side line is replayed. */
    fun importPgn(pgn: String, studyId: String, repertoire: Color?): List<Chapter> {
        if (Pgn.utf8Length(pgn) > PgnTrees.Limits.BYTES) throw LunaError("payload_too_large", "That PGN is larger than 1 MB")
        val games = PgnParser.parse(pgn).filter { it.root.children.isNotEmpty() || "FEN" in it.headers || "ChapterName" in it.headers }
        if (games.isEmpty()) throw LunaError("invalid_pgn", "No moves found in that PGN")
        if (games.size > Pgn.MAX_GAMES) throw LunaError("invalid_pgn", "Import at most ${Pgn.MAX_GAMES} games at a time")
        return games.mapIndexed { index, game ->
            val where = if (games.size > 1) "Game ${index + 1}: " else ""
            if ((game.headers["Variant"] ?: "standard").lowercase() !in setOf("standard", "")) throw LunaError("invalid_pgn", "${where}only standard chess is supported")
            val root = game.headers["FEN"]?.let { Position.fromStrictFen(it) } ?: Position.start()
            var count = 0
            fun build(children: List<PgnNode>, position: Position, ply: Int): List<PrepNode> = children.map { child ->
                if (++count > MAX_NODES || ply > MAX_PLIES) throw LunaError("invalid_pgn", "${where}too many moves for one chapter")
                val uci = position.parseSan(child.san) ?: throw LunaError("invalid_pgn", "${where}${child.san} is not legal at move ${(ply + 1) / 2}")
                val after = position.play(uci)
                val comments = child.comments.orEmpty()
                PrepNode(
                    uci, position.legalMoves().first { it.uci == uci }.san, after.fen(), build(child.children, after, ply + 1),
                    comment = comments.map { JsText.trim(PgnParser.commentText(it).replace(STATUS, "")) }.filter { it.isNotEmpty() }.joinToString(" ").take(MAX_COMMENT).ifEmpty { null },
                    nags = child.nags.orEmpty().distinct().filter { it in 1..255 }.take(8),
                    status = STATUS.find(comments.joinToString(" "))?.groupValues?.get(1),
                    shapes = shapes(comments.joinToString(" ")).ifEmpty { null },
                )
            }.distinctBy { it.uci } // a repeated side line keeps its first copy
            val intro = game.comments.orEmpty().joinToString(" ")
            Chapter(
                id = "", studyId = studyId,
                title = title(listOf("ChapterName", "Event").firstNotNullOfOrNull { h -> game.headers[h]?.trim()?.takeIf { it.isNotEmpty() && it != "?" } } ?: "Chapter ${index + 1}"),
                repertoire = repertoire ?: Color.entries.firstOrNull { it.code == game.headers["Repertoire"] },
                initialFen = root.fen(), children = build(game.root.children, root, 1), headers = LinkedHashMap(game.headers),
                rootComment = PgnParser.commentText(intro).take(MAX_COMMENT), rootShapes = shapes(intro),
            )
        }
    }
}

/** The moves the player has prepared, by position (desktop `repertoireIndex`). Chapters without a side don't count. */
class Repertoire(chapters: List<Chapter>) {
    /** [own]: moves the player chose. [prepared]: those and the lines Stockfish added. */
    class Moves(val own: MutableSet<String> = LinkedHashSet(), val prepared: MutableSet<String> = LinkedHashSet())

    private val index = Color.entries.associateWith { HashMap<String, Moves>() }

    init {
        for (chapter in chapters) {
            val moves = index[chapter.repertoire ?: continue]!!
            fun add(key: String, children: List<PrepNode>) {
                if (children.isEmpty()) return
                val here = moves.getOrPut(key) { Moves() }
                for (n in children) {
                    if (n.status == null || n.status == PrepStatus.THEORY || n.status == PrepStatus.REPERTOIRE) { here.own += n.uci; here.prepared += n.uci }
                    else if (n.status == PrepStatus.ENGINE) here.prepared += n.uci
                }
            }
            add(PrepFen.key(chapter.initialFen), chapter.children)
            for (a in chapter.arrivals) add(a.key, a.node.children)
        }
    }

    private fun at(side: Color?, key: String) = (side?.let(::listOf) ?: Color.entries).mapNotNull { index.getValue(it)[key] }
    fun own(side: Color?, key: String): Set<String> = at(side, key).flatMapTo(LinkedHashSet()) { it.own }
    fun prepared(side: Color?, key: String): Set<String> = at(side, key).flatMapTo(LinkedHashSet()) { it.prepared }
}
