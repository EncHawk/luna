package app.luna.chess.ui.board

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.changedToUp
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
import androidx.compose.ui.util.lerp
import app.luna.chess.core.BoardPrefs
import app.luna.chess.core.Coordinates
import app.luna.chess.core.fake.FakeChessGame
import app.luna.chess.core.model.Move
import app.luna.chess.core.model.Piece
import app.luna.chess.core.model.PieceType
import app.luna.chess.core.model.PositionView
import app.luna.chess.core.model.Side
import app.luna.chess.core.model.Squares
import app.luna.chess.ui.common.TextButton
import app.luna.chess.ui.theme.ArrowColors
import app.luna.chess.ui.theme.LunaTheme
import app.luna.chess.ui.theme.boardColors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin

enum class ArrowKind(val color: Color) {
    BEST(ArrowColors.Best), ALT(ArrowColors.Alt), THREAT(ArrowColors.Threat),
    CLAIM(ArrowColors.Claim), HUMAN(ArrowColors.Human), GUESS(ArrowColors.Guess),
}

data class BoardArrow(val from: Int, val to: Int, val kind: ArrowKind)

/** The pieces of a position by square, without checking that it is a legal one. */
internal fun piecesOf(fen: String): Map<Int, Piece> = buildMap {
    fen.substringBefore(' ').split('/').forEachIndexed { row, rank ->
        var file = 0
        for (ch in rank) if (ch.isDigit()) file += ch - '0' else { Piece.fromFenChar(ch)?.let { put(Squares.of(file, 7 - row), it) }; file++ }
    }
}

/**
 * The pieces [move] puts on their squares, to draw as shadows when something else was played: with castling the rook
 * too, with a promotion the new piece. [fen] is the position the move belongs to.
 */
fun shadowsOf(fen: String, move: Move): Map<Int, Piece> {
    val piece = piecesOf(fen)[move.from] ?: return emptyMap()
    val arrives = move.uci.getOrNull(4)?.let(PieceType::fromLetter)?.let { piece.copy(type = it) } ?: piece
    val files = move.to - move.from
    val castles = piece.type == PieceType.KING && (files == 2 || files == -2)
    return if (castles) mapOf(move.to to arrives, move.from + files / 2 to Piece(piece.side, PieceType.ROOK)) else mapOf(move.to to arrives)
}

/** [shadowsOf] for a screen: nothing while there is no [move] that should have been played. */
@Composable
fun rememberShadows(fen: String?, move: Move?): Map<Int, Piece> =
    remember(fen, move) { if (fen == null || move == null) emptyMap() else shadowsOf(fen, move) }

/** Screen position of a square: column/row from the top-left for the given orientation. */
internal fun cellOf(sq: Int, orientation: Side): Pair<Int, Int> =
    if (orientation == Side.WHITE) Squares.file(sq) to 7 - Squares.rank(sq) else 7 - Squares.file(sq) to Squares.rank(sq)

internal fun squareAt(col: Int, row: Int, orientation: Side): Int =
    if (orientation == Side.WHITE) Squares.of(col, 7 - row) else Squares.of(7 - col, row)

/** Where the squares are on screen, shared by drawing and touch so both always agree. */
private class BoardGrid(width: Float, private val margin: Float, private val orientation: Side) {
    val sq = (width - margin) / 8f
    fun topLeft(square: Int): Offset { val (c, r) = cellOf(square, orientation); return Offset(margin + c * sq, r * sq) }
    fun centre(square: Int): Offset = topLeft(square) + Offset(sq / 2, sq / 2)
    fun badge(square: Int): Offset = topLeft(square) + Offset(sq * 0.81f, sq * 0.19f)

    /** The square at [p], or null in the margin or off the board. */
    fun under(p: Offset): Int? {
        val col = floor((p.x - margin) / sq).toInt()
        val row = floor(p.y / sq).toInt()
        return if (col in 0..7 && row in 0..7) squareAt(col, row, orientation) else null
    }

    /** Centre of a piece held at [finger]: above it, but not so far above the board that the app bar covers it. */
    fun hand(finger: Offset): Offset = Offset(finger.x, (finger.y - sq * 0.95f).coerceAtLeast(-sq * 0.2f))
}

private const val HELD_ZOOM = 1.8f
private const val FLY_HOME_MILLIS = 120
private const val DROP_WAIT_MILLIS = 250L
private const val SHADOW_ALPHA = 0.7f
private const val TAKEN_ALPHA = 0.25f

/**
 * What touch has done to one position. A new position gets a new object, so a selection, a held piece or an
 * open promotion can never outlive the position it belongs to.
 */
private class BoardTouch {
    var selected by mutableStateOf<Int?>(null)
    var promotion by mutableStateOf<List<Move>?>(null)

    /** Home square of the piece drawn off the board's grid: in the hand, just dropped, or flying home. */
    var held by mutableStateOf<Int?>(null)
    /** Centre and size of the held piece. They change every frame, so read them only while drawing. */
    var at by mutableStateOf(Offset.Zero)
    var zoom by mutableFloatStateOf(1f)
    /** Square under the finger during a drag. */
    var over by mutableStateOf<Int?>(null)
    /** The move a drop made, while the held piece waits on its target for the new position. */
    var dropped by mutableStateOf<Move?>(null)
    private var home = Offset.Zero
    private var flight: Job? = null

    fun lift(from: Int, grid: BoardGrid) {
        rest()
        selected = from
        home = grid.centre(from)
        zoom = HELD_ZOOM
        held = from
    }

    /** Everything back on its square at once. */
    fun rest() { flight?.cancel(); held = null; over = null; dropped = null }

    /** Returns the held piece to its square after [wait] ms, unless a new position arrives first. */
    fun flyHome(scope: CoroutineScope, animated: Boolean, wait: Long = 0) {
        over = null
        flight?.cancel()
        flight = scope.launch {
            delay(wait)
            dropped = null
            val start = at
            val startZoom = zoom
            if (animated) animate(0f, 1f, animationSpec = tween(FLY_HOME_MILLIS)) { t, _ -> at = lerp(start, home, t); zoom = lerp(startZoom, 1f, t) }
            held = null
        }
    }
}

private enum class Gesture { PRESS, DRAG }

/**
 * The board. Drag a piece to its target, or tap it and then the target; promotions ask for the piece. The
 * orientation is only ever what the caller passes: the board never flips by itself after a move. It
 * never steps through the game either: that is for the arrows and the move list.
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
    /** Pieces that should have gone here, from [shadowsOf]. What they would have taken fades behind them. */
    shadows: Map<Int, Piece> = emptyMap(),
    prefs: BoardPrefs = BoardPrefs(),
    badgeSquare: Int? = null,
    /** A verdict such as "??" on the badge; without one it shows sparkles: ask Luna to explain. */
    badgeLabel: String? = null,
    onBadgeTap: () -> Unit = {},
) {
    val touch = remember(view?.fen) { BoardTouch() }
    val colors = boardColors(prefs.theme)
    val measurer = rememberTextMeasurer()
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val previous = remember { arrayOfNulls<Pair<PositionView?, BoardTouch>>(1) }
    val badgeColor = MaterialTheme.colorScheme.primary
    val badgeInk = MaterialTheme.colorScheme.onPrimary
    val margin = if (prefs.coordinates == Coordinates.OUTSIDE) 14.dp else 0.dp
    // The gesture handler outlives recompositions, so it reads everything through these.
    val currentTouch by rememberUpdatedState(touch)
    val currentView by rememberUpdatedState(view)
    val currentOrientation by rememberUpdatedState(orientation)
    val currentMargin by rememberUpdatedState(margin)
    val currentAnimation by rememberUpdatedState(prefs.animation)
    val currentInteractive by rememberUpdatedState(interactive)
    val currentOnMove by rememberUpdatedState(onMove)
    val currentBadge by rememberUpdatedState(badgeSquare)
    val currentOnBadge by rememberUpdatedState(onBadgeTap)
    val slide = remember(view?.fen) {
        val drop = previous[0]?.second?.dropped
        val alreadyThere = drop != null && drop.from == lastMove?.from && drop.to == lastMove.to
        Animatable(if (prefs.animation && lastMove != null && !alreadyThere) 0f else 1f)
    }
    LaunchedEffect(view?.fen) {
        val before = previous[0]?.first
        previous[0] = view to touch
        if (prefs.sounds && view != null && lastMove != null) {
            SoundSynth.soundFor(before, view, lastMove.from, lastMove.to)?.let { launch { BoardSounds.play(prefs.soundSet, it) } }
        }
        if (slide.value < 1f) slide.animateTo(1f, tween(150))
    }

    fun tick() = haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)

    fun play(on: BoardTouch, move: Move) {
        on.selected = null
        if (on.dropped != null) on.flyHome(scope, currentAnimation, DROP_WAIT_MILLIS) else on.rest()
        tick()
        currentOnMove(move.uci)
    }

    fun tap(at: Offset, grid: BoardGrid) {
        val target = grid.under(at) ?: return
        currentBadge?.let { if ((at - grid.badge(it)).getDistance() < grid.sq * 0.32f) { currentOnBadge(); return } }
        val on = currentTouch
        val legal = currentView?.legalMoves ?: return
        if (!currentInteractive || on.dropped != null) return
        val moves = legal.filter { it.from == on.selected && it.to == target }
        when {
            moves.size > 1 -> on.promotion = moves
            moves.size == 1 -> play(on, moves.first())
            else -> on.selected = target.takeIf { t -> t != on.selected && legal.any { it.from == t } }
        }
    }

    fun drop(on: BoardTouch, target: Int?, grid: BoardGrid) {
        val moves = currentView?.legalMoves.orEmpty().filter { it.from == on.held && it.to == target }
        if (moves.isEmpty()) { on.flyHome(scope, currentAnimation); return }
        on.over = null
        on.at = grid.centre(moves.first().to)
        on.zoom = 1f
        on.dropped = moves.first()
        if (moves.size > 1) on.promotion = moves else play(on, moves.first())
    }

    Box(modifier.aspectRatio(1f)) {
        Canvas(
            Modifier
                .fillMaxSize()
                .semantics { contentDescription = "Chess board, ${view?.statusLabel ?: "loading"}" }
                // Otherwise pulling an edge-file piece inwards is the system's back gesture.
                .then(if (interactive) Modifier.systemGestureExclusion() else Modifier)
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        down.consume()
                        val on = currentTouch
                        val facing = currentOrientation
                        val grid = BoardGrid(size.width.toFloat(), currentMargin.toPx(), facing)
                        val start = grid.under(down.position)
                        val piece = start?.takeIf { s -> currentInteractive && on.dropped == null && currentView?.legalMoves.orEmpty().any { it.from == s } }
                        val slop = viewConfiguration.touchSlop
                        var gesture = Gesture.PRESS
                        var release: PointerInputChange? = null
                        try {
                            while (true) {
                                val event = awaitPointerEvent()
                                // Only the first finger counts. Consumed means a parent took over or the system cancelled.
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                if (change.isConsumed) break
                                val stale = currentTouch !== on || !currentInteractive || currentOrientation != facing
                                if (gesture == Gesture.DRAG && stale) break
                                if (change.changedToUp()) { change.consume(); release = change; break }
                                val moved = change.position - down.position
                                if (gesture == Gesture.PRESS && piece != null && moved.getDistance() > slop) {
                                    if (stale) break
                                    gesture = Gesture.DRAG
                                    on.lift(piece, grid)
                                    tick()
                                }
                                when (gesture) {
                                    Gesture.DRAG -> {
                                        on.at = grid.hand(change.position)
                                        on.over = grid.under(change.position)
                                        event.changes.forEach { it.consume() }
                                    }
                                    // A scrolling parent consumes after us, so look again once it has had its turn.
                                    Gesture.PRESS -> if (awaitPointerEvent(PointerEventPass.Final).changes.any { it.id == down.id && it.isConsumed }) break
                                }
                            }
                        } finally {
                            if (gesture == Gesture.DRAG && release == null) on.flyHome(scope, currentAnimation)
                        }
                        val end = release?.position ?: return@awaitEachGesture
                        when (gesture) {
                            Gesture.DRAG -> drop(on, grid.under(end), grid)
                            Gesture.PRESS -> if (grid.under(end) == start || (end - down.position).getDistance() <= slop) tap(down.position, grid)
                        }
                    }
                },
        ) {
            val m = margin.toPx()
            val grid = BoardGrid(size.width, m, orientation)
            val sq = grid.sq
            fun topLeft(square: Int): Offset = grid.topLeft(square)
            fun centre(square: Int): Offset = grid.centre(square)

            for (s in 0 until 64) {
                val dark = (Squares.file(s) + Squares.rank(s)) % 2 == 0
                drawRect(if (dark) colors.dark else colors.light, topLeft(s), Size(sq, sq))
            }
            lastMove?.let { mv -> listOf(mv.from, mv.to).forEach { drawRect(colors.lastMove, topLeft(it), Size(sq, sq)) } }
            highlights.forEach { drawRect(colors.highlight, topLeft(it), Size(sq, sq)) }
            view?.kingInCheckSquare?.let { k -> drawCircle(Color(0x99D64545), sq * 0.5f, centre(k)) }
            touch.selected?.let { drawRect(colors.selected, topLeft(it), Size(sq, sq)) }
            touch.over?.let { t ->
                // The finger covers the square itself, so a ring around it shows where the piece will land.
                drawRect(colors.selected, topLeft(t), Size(sq, sq))
                clipRect(left = m, bottom = sq * 8) { drawCircle(Color(0x40FFFFFF), sq, centre(t)) }
            }
            drawCoordinates(this, prefs.coordinates, orientation, m, sq, colors.coordLight, colors.coordDark, measurer)

            // Where the player's own piece stands there is nothing to add: the arrow says which one should have come.
            val ghosts = shadows.filter { (s, piece) -> view?.board?.get(s)?.side != piece.side }
            view?.board?.forEachIndexed { s, piece ->
                if (piece == null || s == touch.held || s == touch.dropped?.to) return@forEachIndexed
                val scale = prefs.pieceSize.scale
                val inset = sq * (1 - scale) / 2
                var origin = topLeft(s) + Offset(inset, inset)
                if (lastMove != null && s == lastMove.to && slide.value < 1f) {
                    val from = topLeft(lastMove.from) + Offset(inset, inset)
                    origin = from + (origin - from) * slide.value
                }
                if (s in ghosts) faded(TAKEN_ALPHA) { drawPiece(piece, origin, sq * scale) } else drawPiece(piece, origin, sq * scale)
            }
            val shown = view
            val from = touch.selected
            if (shown != null && from != null) {
                shown.legalMoves.filter { it.from == from }.map { it.to }.distinct().forEach { t ->
                    if (shown.board[t] != null) drawCircle(Color(0x66162C27), sq * 0.46f, centre(t), style = Stroke(sq * 0.08f))
                    else drawCircle(Color(0x66162C27), sq * 0.15f, centre(t))
                }
            }
            // An arrow to a shadow ends beside it: under a see-through piece its head would only blur both.
            arrows.forEach { a -> drawArrow(centre(a.from), centre(a.to), sq, a.kind.color, gap = if (a.to in ghosts) sq * 0.4f else 0f) }
            // They fade in while the move that was played arrives.
            if (ghosts.isNotEmpty()) faded(SHADOW_ALPHA * slide.value) {
                val side = sq * prefs.pieceSize.scale
                ghosts.forEach { (s, piece) -> drawPiece(piece, centre(s) - Offset(side / 2, side / 2), side) }
            }
            badgeSquare?.let { b ->
                val c = grid.badge(b)
                drawCircle(badgeInk, sq * 0.23f, c)
                drawCircle(badgeColor, sq * 0.2f, c)
                if (badgeLabel == null) drawSparkles(c, sq * 0.2f, badgeInk) else {
                    val layout = measurer.measure(badgeLabel, TextStyle(color = badgeInk, fontWeight = FontWeight.Bold, fontSize = (sq * 0.22f).toSp()))
                    drawText(layout, topLeft = c - Offset(layout.size.width / 2f, layout.size.height / 2f))
                }
            }
        }
        // Its own layer, so following the finger redraws one piece and not the board.
        Canvas(Modifier.fillMaxSize().graphicsLayer()) {
            val piece = touch.held?.let { view?.board?.get(it) } ?: return@Canvas
            val side = BoardGrid(size.width, margin.toPx(), orientation).sq * prefs.pieceSize.scale * touch.zoom
            drawPiece(piece, touch.at - Offset(side / 2, side / 2), side)
        }
        touch.promotion?.let { options ->
            PromotionDialog(
                side = view?.turn ?: Side.WHITE,
                onPick = { type -> touch.promotion = null; options.firstOrNull { it.promotion == type }?.let { play(touch, it) } },
                onDismiss = { touch.promotion = null; touch.selected = null; touch.flyHome(scope, prefs.animation) },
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

/** Draws [content] as one see-through picture, so that overlapping shapes do not show through each other. */
private fun DrawScope.faded(alpha: Float, content: DrawScope.() -> Unit) {
    drawContext.canvas.saveLayer(Rect(Offset.Zero, size), Paint().also { it.alpha = alpha })
    content()
    drawContext.canvas.restore()
}

/** An arrow whose tip stops [gap] before [target]. */
private fun DrawScope.drawArrow(from: Offset, target: Offset, sq: Float, color: Color, gap: Float = 0f) {
    val angle = atan2(target.y - from.y, target.x - from.x)
    val to = target - Offset(cos(angle), sin(angle)) * gap
    val head = sq * 0.38f
    val shaftEnd = Offset(to.x - cos(angle) * head * 0.8f, to.y - sin(angle) * head * 0.8f)
    drawLine(color, from, shaftEnd, strokeWidth = sq * 0.16f, cap = StrokeCap.Round)
    val left = Offset(to.x - head * cos(angle - 0.5f), to.y - head * sin(angle - 0.5f))
    val right = Offset(to.x - head * cos(angle + 0.5f), to.y - head * sin(angle + 0.5f))
    drawPath(Path().apply { moveTo(to.x, to.y); lineTo(left.x, left.y); lineTo(right.x, right.y); close() }, color)
}

/** A large four-pointed star with a small one at its top right, inside a circle of [radius]. */
private fun DrawScope.drawSparkles(centre: Offset, radius: Float, color: Color) {
    fun star(at: Offset, r: Float) {
        val waist = r * 0.14f
        drawPath(Path().apply {
            moveTo(at.x, at.y - r)
            quadraticTo(at.x + waist, at.y - waist, at.x + r, at.y)
            quadraticTo(at.x + waist, at.y + waist, at.x, at.y + r)
            quadraticTo(at.x - waist, at.y + waist, at.x - r, at.y)
            quadraticTo(at.x - waist, at.y - waist, at.x, at.y - r)
            close()
        }, color)
    }
    star(centre + Offset(-radius * 0.14f, radius * 0.12f), radius * 0.72f)
    star(centre + Offset(radius * 0.48f, -radius * 0.46f), radius * 0.36f)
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
