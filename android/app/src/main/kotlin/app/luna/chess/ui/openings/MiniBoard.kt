package app.luna.chess.ui.openings

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import app.luna.chess.core.BoardTheme
import app.luna.chess.core.model.Piece
import app.luna.chess.core.model.Side
import app.luna.chess.core.model.Squares
import app.luna.chess.ui.board.cellOf
import app.luna.chess.ui.board.drawPiece
import app.luna.chess.ui.theme.boardColors

private fun pieces(fen: String): List<Pair<Int, Piece>> = buildList {
    fen.substringBefore(' ').split('/').forEachIndexed { row, rank ->
        var file = 0
        for (ch in rank) if (ch.isDigit()) file += ch - '0' else { Piece.fromFenChar(ch)?.let { add(Squares.of(file, 7 - row) to it) }; file++ }
    }
}

/** A picture of a position. It has no touch handling, so a card around it stays one big button. */
@Composable
fun MiniBoard(fen: String, orientation: Side, theme: BoardTheme, modifier: Modifier = Modifier, marks: Set<Int> = emptySet()) {
    val shown = remember(fen) { pieces(fen) }
    val colors = boardColors(theme)
    Canvas(modifier.aspectRatio(1f)) {
        val sq = size.width / 8
        fun at(square: Int) = cellOf(square, orientation).let { (col, row) -> Offset(col * sq, row * sq) }
        for (s in 0 until 64) drawRect(if ((Squares.file(s) + Squares.rank(s)) % 2 == 0) colors.dark else colors.light, at(s), Size(sq, sq))
        marks.forEach { drawRect(colors.lastMove, at(it), Size(sq, sq)) }
        shown.forEach { (square, piece) -> drawPiece(piece, at(square) + Offset(sq * .05f, sq * .05f), sq * .9f) }
    }
}
