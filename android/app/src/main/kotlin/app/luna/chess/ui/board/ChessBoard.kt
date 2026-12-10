package app.luna.chess.ui.board

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import app.luna.chess.core.BoardPrefs
import app.luna.chess.core.Coordinates
import app.luna.chess.core.fake.FakeChessGame
import app.luna.chess.core.model.Move
import app.luna.chess.core.model.Piece
import app.luna.chess.core.model.PieceType
import app.luna.chess.core.model.PositionView
import app.luna.chess.core.model.Side
import app.luna.chess.core.model.Squares
import app.luna.chess.ui.theme.ArrowColors
import app.luna.chess.ui.theme.LunaTheme
import app.luna.chess.ui.theme.boardColors
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

enum class ArrowKind(val color: Color) {
    BEST(ArrowColors.Best), ALT(ArrowColors.Alt), THREAT(ArrowColors.Threat),
    CLAIM(ArrowColors.Claim), HUMAN(ArrowColors.Human), GUESS(ArrowColors.Guess),
}

data class BoardArrow(val from: Int, val to: Int, val kind: ArrowKind)

/** Screen position of a square: column/row from the top-left for the given orientation. */
internal fun cellOf(sq: Int, orientation: Side): Pair<Int, Int> =
    if (orientation == Side.WHITE) Squares.file(sq) to 7 - Squares.rank(sq) else 7 - Squares.file(sq) to Squares.rank(sq)

internal fun squareAt(col: Int, row: Int, orientation: Side): Int =
    if (orientation == Side.WHITE) Squares.of(col, 7 - row) else Squares.of(7 - col, row)

/**
 * The board. Tap a piece, then a target; promotions ask for the piece. The orientation is only ever
 * what the caller passes: the board never flips by itself after a move. A horizontal swipe calls
 * [onSwipe] once per gesture with +1 (next ply, swipe left) or -1 (previous ply, swipe right).
 */
@Composable
fun ChessBoard(
    view: PositionView?,
    orientation: Side,
    modifier: Modifier = Modifier,
    interactive: Boolean = false,
    onMove: (String) -> Unit = {},
    lastMove: Move? = view?.lastMove,
    arrows: List<BoardArrow> = emptyList(),
    highlights: Set<Int> = emptySet(),
    prefs: BoardPrefs = BoardPrefs(),
    badgeSquare: Int? = null,
    badgeLabel: String = "?",
    onBadgeTap: () -> Unit = {},
    onSwipe: ((Int) -> Unit)? = null,
) {
    var selected by remember(view?.fen) { mutableStateOf<Int?>(null) }
    var promotion by remember(view?.fen) { mutableStateOf<List<Move>?>(null) }
    val colors = boardColors(prefs.theme)
    val measurer = rememberTextMeasurer()
    val haptics = LocalHapticFeedback.current
    val badgeColor = MaterialTheme.colorScheme.primary
    val currentView by rememberUpdatedState(view)
    val currentInteractive by rememberUpdatedState(interactive)
    val currentOnMove by rememberUpdatedState(onMove)
    val currentBadge by rememberUpdatedState(badgeSquare)
    val currentOnBadge by rememberUpdatedState(onBadgeTap)
    val currentOnSwipe by rememberUpdatedState(onSwipe)
    val slide = remember { Animatable(1f) }
    LaunchedEffect(view?.fen) {
        if (prefs.animation && lastMove != null) { slide.snapTo(0f); slide.animateTo(1f, tween(150)) } else slide.snapTo(1f)
    }
    val margin = if (prefs.coordinates == Coordinates.OUTSIDE) 14.dp else 0.dp

    fun play(move: Move) {
        selected = null
        if (prefs.sounds) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        currentOnMove(move.uci)
    }

    Box(modifier.aspectRatio(1f)) {
        Canvas(
            Modifier
                .fillMaxSize()
                .semantics { contentDescription = "Chess board, ${view?.statusLabel ?: "loading"}" }
                .pointerInput(orientation, margin) {
                    detectTapGestures { offset ->
                        val m = margin.toPx()
                        val sq = (size.width - m) / 8f
                        val local = Offset(offset.x - m, offset.y)
                        if (local.x < 0 || local.y > sq * 8) return@detectTapGestures
                        currentBadge?.let { b ->
                            val (bc, br) = cellOf(b, orientation)
                            val centre = Offset((bc + 1) * sq - sq * 0.16f, br * sq + sq * 0.16f)
                            if (hypot(local.x - centre.x, local.y - centre.y) < sq * 0.32f) { currentOnBadge(); return@detectTapGestures }
                        }
                        val v = currentView ?: return@detectTapGestures
                        if (!currentInteractive) return@detectTapGestures
                        val target = squareAt((local.x / sq).toInt().coerceIn(0, 7), (local.y / sq).toInt().coerceIn(0, 7), orientation)
                        val from = selected
                        if (from != null) {
                            val candidates = v.legalMoves.filter { it.from == from && it.to == target }
                            when {
                                candidates.size > 1 -> promotion = candidates
                                candidates.size == 1 -> play(candidates.first())
                                else -> selected = if (v.legalMoves.any { it.from == target } && target != from) target else null
                            }
                        } else if (v.legalMoves.any { it.from == target }) selected = target
                    }
                }
                .pointerInput(Unit) {
                    var total = 0f
                    detectHorizontalDragGestures(
                        onDragStart = { total = 0f },
                        onDragEnd = {
                            val swipe = currentOnSwipe
                            if (swipe != null && abs(total) > 48.dp.toPx()) swipe(if (total < 0) 1 else -1)
                        },
                    ) { change, dx -> total += dx; change.consume() }
                },
        ) {
            val m = margin.toPx()
            val boardPx = size.width - m
            val sq = boardPx / 8f
            fun topLeft(square: Int): Offset { val (c, r) = cellOf(square, orientation); return Offset(m + c * sq, r * sq) }
            fun centre(square: Int): Offset = topLeft(square) + Offset(sq / 2, sq / 2)

            for (s in 0 until 64) {
                val dark = (Squares.file(s) + Squares.rank(s)) % 2 == 0
                drawRect(if (dark) colors.dark else colors.light, topLeft(s), Size(sq, sq))
            }
            lastMove?.let { mv -> listOf(mv.from, mv.to).forEach { drawRect(colors.lastMove, topLeft(it), Size(sq, sq)) } }
            highlights.forEach { drawRect(colors.highlight, topLeft(it), Size(sq, sq)) }
            view?.kingInCheckSquare?.let { k -> drawCircle(Color(0x99D64545), sq * 0.5f, centre(k)) }
            selected?.let { drawRect(colors.selected, topLeft(it), Size(sq, sq)) }
            drawCoordinates(this, prefs.coordinates, orientation, m, sq, colors.coordLight, colors.coordDark, measurer)

            view?.board?.forEachIndexed { s, piece ->
                if (piece == null) return@forEachIndexed
                val scale = prefs.pieceSize.scale
                val inset = sq * (1 - scale) / 2
                var origin = topLeft(s) + Offset(inset, inset)
                if (lastMove != null && s == lastMove.to && slide.value < 1f) {
                    val from = topLeft(lastMove.from) + Offset(inset, inset)
                    origin = from + (origin - from) * slide.value
                }
                drawPiece(piece, origin, sq * scale)
            }
            val shown = view
            val from = selected
            if (shown != null && from != null) {
                shown.legalMoves.filter { it.from == from }.map { it.to }.distinct().forEach { t ->
                    if (shown.board[t] != null) drawCircle(Color(0x664C5FD5), sq * 0.46f, centre(t), style = Stroke(sq * 0.08f))
                    else drawCircle(Color(0x664C5FD5), sq * 0.15f, centre(t))
                }
            }
            arrows.forEach { a -> drawArrow(centre(a.from), centre(a.to), sq, a.kind.color) }
            badgeSquare?.let { b ->
                val (bc, br) = cellOf(b, orientation)
                val c = Offset(m + (bc + 1) * sq - sq * 0.16f, br * sq + sq * 0.16f)
                drawCircle(Color.White, sq * 0.2f, c)
                drawCircle(badgeColor, sq * 0.17f, c)
                val layout = measurer.measure(badgeLabel, TextStyle(color = Color.White, fontWeight = FontWeight.Bold, fontSize = (sq * 0.22f).toSp()))
                drawText(layout, topLeft = c - Offset(layout.size.width / 2f, layout.size.height / 2f))
            }
        }
        promotion?.let { options ->
            PromotionDialog(
                side = view?.turn ?: Side.WHITE,
                onPick = { type -> promotion = null; options.firstOrNull { it.promotion == type }?.let(::play) },
                onDismiss = { promotion = null; selected = null },
            )
        }
    }
}

private fun drawCoordinates(
    scope: DrawScope, mode: Coordinates, orientation: Side, margin: Float, sq: Float,
    onDark: Color, onLight: Color, measurer: androidx.compose.ui.text.TextMeasurer,
) = with(scope) {
    if (mode == Coordinates.OFF) return@with
    val style = TextStyle(fontSize = (sq * 0.2f).toSp(), fontWeight = FontWeight.SemiBold)
    for (i in 0 until 8) {
        val fileSq = squareAt(i, 7, orientation)
        val rankSq = squareAt(0, i, orientation)
        val fileLabel = "${'a' + Squares.file(fileSq)}"
        val rankLabel = "${Squares.rank(rankSq) + 1}"
        if (mode == Coordinates.INSIDE) {
            val fileDark = (Squares.file(fileSq) + Squares.rank(fileSq)) % 2 == 0
            val f = measurer.measure(fileLabel, style.copy(color = if (fileDark) onLight else onDark))
            drawText(f, topLeft = Offset(margin + (i + 1) * sq - f.size.width - sq * 0.05f, 8 * sq - f.size.height))
            val rankDark = (Squares.file(rankSq) + Squares.rank(rankSq)) % 2 == 0
            val r = measurer.measure(rankLabel, style.copy(color = if (rankDark) onLight else onDark))
            drawText(r, topLeft = Offset(margin + sq * 0.05f, i * sq + sq * 0.03f))
        } else {
            val color = Color(0xFF8A8CA0)
            val f = measurer.measure(fileLabel, style.copy(color = color))
            drawText(f, topLeft = Offset(margin + i * sq + (sq - f.size.width) / 2, size.height - f.size.height.toFloat()))
            val r = measurer.measure(rankLabel, style.copy(color = color))
            drawText(r, topLeft = Offset((margin - r.size.width) / 2, i * sq + (sq - r.size.height) / 2))
        }
    }
}

private fun DrawScope.drawArrow(from: Offset, to: Offset, sq: Float, color: Color) {
    val angle = atan2(to.y - from.y, to.x - from.x)
    val head = sq * 0.38f
    val shaftEnd = Offset(to.x - cos(angle) * head * 0.8f, to.y - sin(angle) * head * 0.8f)
    drawLine(color, from, shaftEnd, strokeWidth = sq * 0.16f, cap = StrokeCap.Round)
    val left = Offset(to.x - head * cos(angle - 0.5f), to.y - head * sin(angle - 0.5f))
    val right = Offset(to.x - head * cos(angle + 0.5f), to.y - head * sin(angle + 0.5f))
    drawPath(Path().apply { moveTo(to.x, to.y); lineTo(left.x, left.y); lineTo(right.x, right.y); close() }, color)
}

@Composable
fun PromotionDialog(side: Side, onPick: (PieceType) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Promote to") },
        text = {
            Row {
                listOf(PieceType.QUEEN, PieceType.ROOK, PieceType.BISHOP, PieceType.KNIGHT).forEach { type ->
                    Surface(
                        onClick = { onPick(type) },
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier.padding(4.dp).size(56.dp).semantics { contentDescription = type.name.lowercase() },
                    ) {
                        Canvas(Modifier.fillMaxSize().padding(4.dp)) { drawPiece(Piece(side, type), Offset.Zero, size.minDimension) }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Preview(widthDp = 360, heightDp = 360)
@Composable
private fun ChessBoardPreview() {
    val game = FakeChessGame()
    val view = game.play(game.startFen, "e2e4")!!
    LunaTheme {
        Box(Modifier.background(Color.Black)) {
            ChessBoard(
                view, Side.WHITE, interactive = true,
                arrows = listOf(BoardArrow(Squares.parse("g8")!!, Squares.parse("f6")!!, ArrowKind.BEST)),
                badgeSquare = view.lastMove!!.to,
            )
        }
    }
}
