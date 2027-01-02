package app.luna.chess.core

import app.luna.chess.core.model.Advantage
import app.luna.chess.core.model.Piece
import app.luna.chess.core.model.PieceType.BISHOP
import app.luna.chess.core.model.PieceType.KNIGHT
import app.luna.chess.core.model.PieceType.PAWN
import app.luna.chess.core.model.PieceType.QUEEN
import app.luna.chess.core.model.PieceType.ROOK
import app.luna.chess.core.model.Side
import org.junit.Assert.assertEquals
import org.junit.Test

class AdvantageTest {
    private fun board(pieces: String) = pieces.map { Piece.fromFenChar(it) }
    private fun both(pieces: String) = Side.entries.associateWith { Advantage.of(board(pieces), it) }

    @Test fun nothingToShowWhenEqual() = both("KQRPkqrp").values.forEach {
        assertEquals(emptyList<Any>(), it.pieces); assertEquals(0, it.points); assertEquals("", it.label)
    }

    @Test fun onlyTheSideAheadHasPoints() {
        val a = both("KQNPPPkpp")
        assertEquals(listOf(QUEEN, KNIGHT, PAWN), a.getValue(Side.WHITE).pieces); assertEquals(13, a.getValue(Side.WHITE).points)
        assertEquals(Advantage(Side.BLACK, emptyList(), 0), a.getValue(Side.BLACK))
    }

    @Test fun unequalTradesShowOnBothSides() {
        val a = both("KQkrbpp")
        assertEquals(listOf(QUEEN), a.getValue(Side.WHITE).pieces); assertEquals("queen for rook, bishop and two pawns: 9 to 10", 0, a.getValue(Side.WHITE).points)
        assertEquals(listOf(ROOK, BISHOP, PAWN, PAWN), a.getValue(Side.BLACK).pieces); assertEquals(1, a.getValue(Side.BLACK).points)
        assertEquals("Black: rook, bishop, 2 pawns more, 1 point ahead", a.getValue(Side.BLACK).label)
        val even = both("KBkn")
        assertEquals("White: bishop more", even.getValue(Side.WHITE).label); assertEquals(0, even.getValue(Side.BLACK).points)
    }

    @Test fun aPromotedPawnCountsAsWhatItIsNow() = assertEquals(listOf(QUEEN), both("KQQkqp").getValue(Side.WHITE).pieces)
}
