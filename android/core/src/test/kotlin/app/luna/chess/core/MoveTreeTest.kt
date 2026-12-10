package app.luna.chess.core

import app.luna.chess.core.fake.FakeChessGame
import app.luna.chess.core.fake.SampleData
import app.luna.chess.core.model.Nag
import app.luna.chess.core.tree.MoveTree
import app.luna.chess.core.tree.PgnImport
import app.luna.chess.core.tree.PgnImporter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MoveTreeTest {
    private val game = FakeChessGame()

    private fun MoveTree.play(parent: Int, uci: String): Pair<MoveTree, Int> {
        val v = game.play(fenAt(parent), uci)!!
        return add(parent, uci, v.lastMove!!.san, v.fen)
    }

    @Test fun sampleGamesParse() {
        val opera = game.parsePgn(SampleData.OPERA.pgn) as PgnResult.Ok
        assertEquals(33, opera.moves.size)
        assertEquals("Rd8#", opera.moves.last().san)
        val immortal = game.parsePgn(SampleData.IMMORTAL.pgn) as PgnResult.Ok
        assertEquals(45, immortal.moves.size)
        assertEquals("Be7#", immortal.moves.last().san)
        val learner = game.parsePgn(SampleData.LEARNER.pgn) as PgnResult.Ok
        assertEquals("Qxf7#", learner.moves.last().san)
    }

    @Test fun variationsPromoteDeleteAndExport() {
        var tree = MoveTree.start()
        val (t1, e4) = tree.play(MoveTree.ROOT, "e2e4"); tree = t1
        val (t2, e5) = tree.play(e4, "e7e5"); tree = t2
        val (t3, c5) = tree.play(e4, "c7c5"); tree = t3
        val (t4, nf3) = tree.play(c5, "g1f3"); tree = t4
        assertEquals(listOf(e5, c5), tree.node(e4).children)
        assertTrue(tree.isMainline(e5))
        assertFalse(tree.isMainline(nf3))
        assertEquals(listOf(e4, c5, nf3), tree.lineThrough(c5))
        tree = tree.withComment(e5, "Classical").toggleNag(c5, Nag.INTERESTING)
        assertEquals("1. e4 e5 {Classical} (1... c5 $5 2. Nf3) *", tree.toPgn())

        val promoted = tree.promote(nf3)
        assertEquals(listOf(c5, e5), promoted.node(e4).children)

        val (deleted, select) = tree.deleteFrom(c5)
        assertEquals(e4, select)
        assertEquals(listOf(e5), deleted.node(e4).children)
        assertFalse(nf3 in deleted.nodes)
    }

    @Test fun pgnWithVariationsRoundTrips() {
        val pgn = "1. e4 e5 (1... c5 2. Nf3 d6) 2. Nf3 {Develops} Nc6 $1 *"
        val imported = PgnImporter.import(pgn, game) as PgnImport.Ok
        assertEquals(4, imported.tree.mainline.size)
        assertEquals("1. e4 e5 (1... c5 2. Nf3 d6) 2. Nf3 {Develops} 2... Nc6 $1 *", imported.tree.toPgn())
    }

    @Test fun badPgnReportsTheMove() {
        val r = PgnImporter.import("1. e4 e5 2. Ke3", game)
        assertTrue(r is PgnImport.Error && "Ke3" in r.message)
    }
}
