package app.luna.chess.core

import app.luna.chess.core.fake.FakeChessGame
import app.luna.chess.core.fake.Position
import app.luna.chess.core.fake.Rules
import app.luna.chess.core.model.GameStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RulesTest {
    private val game = FakeChessGame()

    private fun perft(p: Position, depth: Int): Long {
        if (depth == 0) return 1
        val moves = Rules.legalMoves(p)
        if (depth == 1) return moves.size.toLong()
        return moves.sumOf { perft(Rules.apply(p, it), depth - 1) }
    }

    @Test fun perftFromStart() {
        val p = Rules.parse(Rules.START_FEN)
        assertEquals(20L, perft(p, 1))
        assertEquals(400L, perft(p, 2))
        assertEquals(8902L, perft(p, 3))
    }

    @Test fun perftKiwipeteCoversCastlingPromotionEnPassant() {
        val p = Rules.parse("r3k2r/p1ppqpb1/bn2pnp1/3PN3/1p2P3/2N2Q1p/PPPBBPPP/R3K2R w KQkq - 0 1")
        assertEquals(48L, perft(p, 1))
        assertEquals(2039L, perft(p, 2))
    }

    @Test fun perftPosition3() {
        val p = Rules.parse("8/2p5/3p4/KP5r/1R3p1k/8/4P1P1/8 w - - 0 1")
        assertEquals(14L, perft(p, 1))
        assertEquals(191L, perft(p, 2))
        assertEquals(2812L, perft(p, 3))
    }

    @Test fun sanHasDisambiguationCheckAndMate() {
        val byFile = game.view("4k3/8/8/8/8/8/8/1N2KN2 w - - 0 1").legalMoves.map { it.san }
        assertTrue("Nbd2/Nfd2 expected in $byFile", "Nbd2" in byFile && "Nfd2" in byFile)
        val byRank = game.view("4k3/8/8/8/8/1N6/8/1N2K3 w - - 0 1").legalMoves.map { it.san }
        assertTrue("N1d2/N3d2 expected in $byRank", "N1d2" in byRank && "N3d2" in byRank)
        val mate = game.view("6k1/5ppp/8/8/8/8/5PPP/3R2K1 w - - 0 1").legalMoves.map { it.san }
        assertTrue("Rd8# expected in $mate", "Rd8#" in mate)
        val check = game.view("4k3/8/8/8/8/8/8/R3K3 w Q - 0 1").legalMoves.map { it.san }
        assertTrue("Ra8+ expected in $check", "Ra8+" in check && "O-O-O" in check)
    }

    @Test fun matesAndStalemates() {
        assertEquals(GameStatus.CHECKMATE, game.view("rnb1kbnr/pppp1ppp/8/4p3/6Pq/5P2/PPPPP2P/RNBQKBNR w KQkq - 1 3").status)
        assertEquals(GameStatus.STALEMATE, game.view("7k/5Q2/6K1/8/8/8/8/8 b - - 0 1").status)
    }

    @Test fun playRejectsIllegalAndTracksLastMove() {
        assertNull(game.play(game.startFen, "e2e5"))
        val after = game.play(game.startFen, "e2e4")!!
        assertEquals("e4", after.lastMove!!.san)
        assertEquals("rnbqkbnr/pppppppp/8/8/4P3/8/PPPP1PPP/RNBQKBNR b KQkq - 0 1", after.fen)
    }

    @Test fun parseFenRepairsAndRejects() {
        val ok = game.parseFen("8/8/8/4k3/8/8/8/4K3") as FenResult.Ok
        assertEquals("8/8/8/4k3/8/8/8/4K3 w - - 0 1", ok.fen)
        assertTrue(ok.warnings.isNotEmpty())
        assertTrue(game.parseFen("8/8/8/8/8/8/8/8 w - - 0 1") is FenResult.Error)
        assertEquals(game.startFen, (game.parseFen("startpos") as FenResult.Ok).fen)
    }

    @Test fun openingNames() {
        assertEquals("C41", game.opening(listOf("e4", "e5", "Nf3", "d6", "d4"))!!.eco)
        assertNull(game.opening(listOf("a3")))
    }
}
