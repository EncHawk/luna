package app.luna.chess.coach.pgn

import app.luna.chess.coach.Constants
import app.luna.chess.coach.LunaError
import app.luna.chess.coach.chess.JsText
import app.luna.chess.coach.chess.Position
import app.luna.chess.coach.tree.MoveNode
import app.luna.chess.coach.tree.MoveTree
import app.luna.chess.coach.tree.MoveTrees

/** The first game of a PGN as an analysis tree (desktop `PgnTree`). */
data class PgnTree(
    val initialFen: String,
    val headers: Map<String, String>,
    val children: List<MoveNode>,
    val warnings: List<String>,
) {
    val tree: MoveTree get() = MoveTree(children)
}

/** Port of server/chess/pgn-tree.ts. */
object PgnTrees {
    /** Bounds keep a pasted PGN from building an unbounded tree. */
    object Limits {
        const val BYTES = 1024 * 1024
        const val NODES = 5000
        const val DEPTH = 600
    }

    private const val MAX_COMMENT = 4000
    private const val MAX_NAGS = 8

    private fun invalid(ply: Int, token: String, reason: String? = null): Nothing {
        val details = linkedMapOf<String, Any?>("ply" to ply, "token" to token)
        if (reason != null) details["reason"] = reason
        throw LunaError("invalid_pgn", "Ply $ply: $token", details)
    }

    private fun commentText(comments: List<String>?): String {
        val text = (comments ?: emptyList()).map { JsText.trim(PgnParser.commentText(it)) }.filter { it.isNotEmpty() }.joinToString(" ")
        return if (text.length > MAX_COMMENT) text.substring(0, MAX_COMMENT) else text
    }

    /**
     * Parses the first game of a PGN into an analysis tree with side lines, comments and NAGs. Every move of every
     * branch is replayed through [Position], so only legal moves enter the tree.
     */
    fun parsePgnTree(text: String): PgnTree {
        if (Pgn.utf8Length(text) > Limits.BYTES) throw LunaError("payload_too_large", "PGN exceeds 1 MB")
        val games = PgnParser.parse(text)
        val game = games.firstOrNull()
        if (game == null || (game.root.children.isEmpty() && !game.headers.containsKey("FEN"))) invalid(0, "No moves found", "empty")
        val variant = game.headers["Variant"]
        if (!variant.isNullOrEmpty() && variant.lowercase() != "standard") invalid(0, variant, "unsupported_variant")
        val fenHeader = game.headers["FEN"]
        val root = try {
            Position.fromStrictFen(fenHeader ?: Constants.START_FEN)
        } catch (e: LunaError) {
            invalid(0, fenHeader ?: "start", "invalid_start")
        }
        if (Pgn.nativeStartError(game.headers) != null) invalid(0, fenHeader ?: "start", "invalid_start")
        val warnings = ArrayList<String>()
        if (games.size > 1) warnings.add("Loaded the first of ${games.size} games")
        var count = 0
        var skippedComments = 0

        fun build(children: List<PgnNode>, position: Position, parent: List<String>): List<MoveNode> {
            val built = children.map { child ->
                val ply = parent.size + 1
                val token = child.san
                if (++count > Limits.NODES) invalid(ply, token, "too_many_moves")
                if (ply > Limits.DEPTH) invalid(ply, token, "too_deep")
                val uci = position.parseSan(token) ?: invalid(ply, token, "illegal_move")
                val move = position.legalMoves().first { it.uci == uci }
                val after = position.play(uci)
                val path = parent + uci
                val comment = commentText(child.comments)
                if (!child.startingComments.isNullOrEmpty()) skippedComments++
                val nags = child.nags?.takeIf { it.isNotEmpty() }?.distinct()?.filter { it in 1..255 }?.take(MAX_NAGS)
                MoveNode(
                    id = MoveTrees.nodeId(path), uci = uci, san = move.san, fen = after.fen(),
                    comment = comment.ifEmpty { null }, nags = nags,
                    children = build(child.children, after, path),
                )
            }
            // A repeated side line keeps its first copy.
            return built.distinctBy { it.uci }
        }

        val children = build(game.root.children, root, emptyList())
        if (skippedComments != 0) warnings.add("Skipped $skippedComments comment(s) placed before a move")
        if (!game.comments.isNullOrEmpty()) warnings.add("Skipped the comment before the first move")
        return PgnTree(root.fen(), LinkedHashMap(game.headers), children, warnings)
    }
}
