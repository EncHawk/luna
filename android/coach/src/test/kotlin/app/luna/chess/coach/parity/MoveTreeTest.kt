package app.luna.chess.coach.parity

import app.luna.chess.coach.pgn.PgnTrees
import app.luna.chess.coach.tree.MoveTree
import app.luna.chess.coach.tree.MoveTrees
import org.junit.Test

/** android/parity/move-tree.json: operation sequences, queries, treeToPgn (with re-import) and move numbering. */
class MoveTreeTest {
    private val fixture = Fixtures.load("move-tree.json")

    @Test
    fun operations() {
        val m = Mismatches("move-tree operations")
        var tree = MoveTree.EMPTY
        for ((i, step) in Fixtures.list(fixture["operations"]).map { Fixtures.obj(it) }.withIndex()) {
            val op = step["op"] as String
            val args = Fixtures.obj(step["args"])
            tree = when (op.substringBefore(" (")) {
                "addLine" -> MoveTrees.addLine(tree, Shapes.toPath(args["parentPath"]), Shapes.toEntries(args["entries"]))
                "setComment" -> MoveTrees.setComment(tree, Shapes.toPath(args["path"]), args["text"] as String)
                "toggleNag" -> MoveTrees.toggleNag(tree, Shapes.toPath(args["path"]), (args["nag"] as Double).toInt())
                "promoteNode" -> MoveTrees.promoteNode(tree, Shapes.toPath(args["path"]))
                "deleteNode" -> MoveTrees.deleteNode(tree, Shapes.toPath(args["path"]))
                else -> { m.fail("step $i", "unknown op $op"); tree }
            }
            m.check("step $i $op", step["tree"], Shapes.tree(tree))
        }
        m.assertNone()
    }

    @Test
    fun queries() {
        val q = Fixtures.obj(fixture["queries"])
        val tree = Shapes.toTree(q["tree"])
        val m = Mismatches("move-tree queries")
        fun rows(key: String) = Fixtures.list(q[key]).map { Fixtures.obj(it) }
        for (r in rows("nodeAt")) m.check("nodeAt ${r["path"]}", r["result"], MoveTrees.nodeAt(tree, Shapes.toPath(r["path"]))?.let(Shapes::node))
        for (r in rows("mainContinuation")) m.check("mainContinuation ${r["path"]}", r["result"], MoveTrees.mainContinuation(tree, Shapes.toPath(r["path"])))
        for (r in rows("lineEntries")) m.check("lineEntries ${r["line"]}", r["result"], MoveTrees.lineEntries(tree, Shapes.toPath(r["line"])).map(Shapes::entry))
        for (r in rows("isMainline")) m.check("isMainline ${r["path"]}", r["result"], MoveTrees.isMainline(tree, Shapes.toPath(r["path"])))
        for (r in rows("nodeId")) m.check("nodeId ${r["path"]}", r["result"], MoveTrees.nodeId(Shapes.toPath(r["path"])))
        m.assertNone()
    }

    @Test
    fun treeToPgnAndReimport() {
        val m = Mismatches("move-tree treeToPgn")
        for (row in Fixtures.list(fixture["treeToPgn"]).map { Fixtures.obj(it) }) {
            val name = row["name"] as String
            val pgn = MoveTrees.treeToPgn(Shapes.toTree(row["tree"]), row["initialFen"] as String, Shapes.toHeaders(row["headers"]))
            m.check("$name pgn", row["pgn"], pgn)
            m.check("$name reimport", row["reimport"], Shapes.attempt { Shapes.pgnTree(PgnTrees.parsePgnTree(pgn)) })
        }
        m.assertNone()
    }

    @Test
    fun numbering() {
        val m = Mismatches("move-tree numbering")
        for (row in Fixtures.list(fixture["numbering"]).map { Fixtures.obj(it) }) {
            val fen = row["fen"] as String
            val depth = (row["depth"] as Double).toInt()
            val number = MoveTrees.moveNumber(fen, depth)
            m.check("$fen startPly", row["startPly"], MoveTrees.startPly(fen))
            m.check("$fen depth $depth", row["moveNumber"], mapOf("number" to number.number, "white" to number.white))
        }
        m.assertNone()
    }
}
