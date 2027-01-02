@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)

package app.luna.chess.ui.common

import android.animation.ValueAnimator
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import app.luna.chess.core.model.Advantage
import app.luna.chess.core.model.Level
import app.luna.chess.core.model.Line
import app.luna.chess.core.model.Score
import app.luna.chess.core.model.Piece
import app.luna.chess.core.model.PieceType
import app.luna.chess.core.model.Side
import app.luna.chess.ui.board.drawPiece
import app.luna.chess.ui.theme.ArrowColors

/**
 * Board-first layout shared by Analyze, Review, Learn, Train and Play. Nothing here scrolls the page:
 * the board fills the width (eval bar beside it), the move strip scrolls horizontally in one line, and
 * the tools area takes the remaining height with its own internal scroll.
 */
@Composable
fun BoardScreenLayout(
    board: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    notice: (@Composable () -> Unit)? = null,
    top: @Composable () -> Unit = {},
    evalBar: (@Composable () -> Unit)? = null,
    bottom: @Composable () -> Unit = {},
    moveStrip: @Composable () -> Unit = {},
    controls: @Composable () -> Unit = {},
    tools: @Composable ColumnScope.() -> Unit = {},
) {
    BoxWithConstraints(modifier.fillMaxSize()) {
        val evalWidth = if (evalBar != null) 14.dp else 0.dp
        val boardSize = min(maxWidth - evalWidth, maxHeight * 0.6f)
        Column(Modifier.fillMaxSize()) {
            notice?.invoke()
            top()
            Row(Modifier.fillMaxWidth().height(boardSize), horizontalArrangement = Arrangement.Center) {
                if (evalBar != null) Box(Modifier.width(evalWidth).fillMaxHeight()) { evalBar() }
                Box(Modifier.size(boardSize)) { board() }
            }
            bottom()
            moveStrip()
            controls()
            Column(Modifier.weight(1f).fillMaxWidth(), content = tools)
        }
    }
}

/** One player above or below the board. [board] is the position shown, for the pieces that player is ahead by. */
@Composable
fun PlayerStrip(side: Side, name: String, detail: String = "", toMove: Boolean = false, board: List<Piece?> = emptyList()) {
    Row(
        Modifier.fillMaxWidth().height(28.dp).padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(10.dp).clip(CircleShape)
                .background(if (side == Side.WHITE) Color(0xFFF2F0EA) else Color(0xFF2B2B33))
                .then(if (toMove) Modifier.background(MaterialTheme.colorScheme.secondary.copy(alpha = 0.35f)) else Modifier),
        )
        Spacer(Modifier.width(8.dp))
        Text(name, style = MaterialTheme.typography.labelLarge, fontWeight = if (toMove) FontWeight.Bold else FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 180.dp))
        Spacer(Modifier.width(8.dp))
        Text(
            detail, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
        )
        AdvantageRow(remember(board, side) { Advantage.of(board, side) })
    }
}

private val EDGE_PIECE = 21.dp
/** A longer row, late in a one-sided game, is pushed together, so the player's name keeps its place. */
private val EDGE_ROW = 112.dp

/** What one side has more of, as small pieces, and by how many points it is ahead: a queen for a rook is "♛ +4" here and "♜" there. */
@Composable
private fun AdvantageRow(edge: Advantage) {
    if (edge.pieces.isEmpty() && edge.points == 0) return
    val ink = MaterialTheme.colorScheme.onSurface
    val gap = MaterialTheme.colorScheme.surface
    val steps = edge.pieces.dropLast(1).map { if (it == PieceType.PAWN) 12f else 16f }
    val squeeze = (EDGE_ROW.value / steps.sum().coerceAtLeast(1f)).coerceAtMost(1f)
    val at = steps.runningFold(0f) { x, step -> x + step * squeeze }
    Row(Modifier.padding(start = 6.dp).clearAndSetSemantics { contentDescription = edge.label }, verticalAlignment = Alignment.CenterVertically) {
        if (edge.pieces.isNotEmpty()) Canvas(Modifier.size(at.last().dp + EDGE_PIECE, EDGE_PIECE)) {
            edge.pieces.forEachIndexed { i, type -> drawPiece(type, Offset(at[i].dp.toPx(), 0f), EDGE_PIECE.toPx(), ink, ink, detail = gap) }
        }
        if (edge.points > 0) Text("+${edge.points}", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, maxLines = 1, modifier = Modifier.padding(start = 2.dp))
    }
}

/** One item in the horizontal move strip. [number] is "12." before White moves or "12…" for a first Black move. */
data class StripMove(
    val key: Int,
    val number: String?,
    val san: String,
    val glyph: String = "",
    val tone: Color? = null,
    val selected: Boolean = false,
    val hasAlternatives: Boolean = false,
    val sideLine: Boolean = false,
)

@Composable
fun MoveStrip(moves: List<StripMove>, onSelect: (Int) -> Unit, modifier: Modifier = Modifier, empty: String = "Moves appear here.", leading: (@Composable () -> Unit)? = null) {
    val state = rememberLazyListState()
    val selectedIndex = moves.indexOfFirst { it.selected }
    LaunchedEffect(selectedIndex, moves.size) { if (selectedIndex >= 0) state.animateScrollToItem((selectedIndex - 2).coerceAtLeast(0)) }
    Row(
        modifier.fillMaxWidth().height(40.dp).background(MaterialTheme.colorScheme.surfaceContainer),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        leading?.invoke()
        if (moves.isEmpty()) {
            Text(empty, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 12.dp))
        }
        LazyRow(state = state, contentPadding = PaddingValues(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            itemsIndexed(moves, key = { _, m -> m.key }) { _, m ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    m.number?.let {
                        Text(it, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 6.dp, end = 2.dp))
                    }
                    Surface(
                        onClick = { onSelect(m.key) },
                        shape = RoundedCornerShape(6.dp),
                        color = if (m.selected) MaterialTheme.colorScheme.primary else Color.Transparent,
                        contentColor = if (m.selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                    ) {
                        Text(
                            m.san + m.glyph + if (m.hasAlternatives) " ⌥" else "",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = if (m.sideLine) FontWeight.Normal else FontWeight.SemiBold,
                            color = if (m.selected) MaterialTheme.colorScheme.onPrimary else m.tone ?: MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp),
                        )
                    }
                }
            }
        }
    }
}

data class MenuAction(val label: String, val enabled: Boolean = true, val onClick: () -> Unit)

/** First, back, forward, last · Flip · Ask Luna · more. Each arrow steps exactly one ply. */
@Composable
fun ControlBar(
    modifier: Modifier = Modifier,
    canPrev: Boolean = false,
    canNext: Boolean = false,
    canLast: Boolean = canNext,
    onFirst: (() -> Unit)? = null,
    onPrev: (() -> Unit)? = null,
    onNext: (() -> Unit)? = null,
    onLast: (() -> Unit)? = null,
    onFlip: () -> Unit,
    onExplain: (() -> Unit)? = null,
    menu: List<MenuAction> = emptyList(),
    extra: @Composable () -> Unit = {},
) {
    var open by remember { mutableStateOf(false) }
    Row(modifier.fillMaxWidth().height(44.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        if (onPrev != null) {
            IconButton(onClick = { onFirst?.invoke() }, enabled = canPrev) { Icon(LunaIcons.First, "First move") }
            IconButton(onClick = onPrev, enabled = canPrev) { Icon(LunaIcons.Prev, "Previous move") }
            IconButton(onClick = { onNext?.invoke() }, enabled = canNext) { Icon(LunaIcons.Next, "Next move") }
            IconButton(onClick = { onLast?.invoke() }, enabled = canLast) { Icon(LunaIcons.Last, "Last move") }
        }
        extra()
        Spacer(Modifier.weight(1f))
        IconButton(onClick = onFlip) { Icon(LunaIcons.Flip, "Flip board") }
        if (onExplain != null) IconButton(onClick = onExplain) { Icon(LunaIcons.Luna, "Ask Luna", tint = MaterialTheme.colorScheme.primary) }
        if (menu.isNotEmpty()) Box {
            IconButton(onClick = { open = true }) { Icon(LunaIcons.More, "More actions") }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                menu.forEach { a ->
                    DropdownMenuItem(text = { Text(a.label) }, enabled = a.enabled, onClick = { open = false; a.onClick() })
                }
            }
        }
    }
}

/** [glow]: there is something new in it, so its chip glows in this colour until it is opened. */
data class ToolSection(val id: String, val label: String, val glow: Color? = null, val content: @Composable ColumnScope.() -> Unit)

/** Collapsible tools area: a chip row where at most one section is open; tapping the open chip closes it. */
@Composable
fun ColumnScope.ToolSections(sections: List<ToolSection>, openId: String?, onToggle: (String) -> Unit, header: (@Composable () -> Unit)? = null) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        sections.forEach { s ->
            val selected = s.id == openId
            val glow = s.glow.takeIf { !selected }
            FilterChip(
                selected = selected, onClick = { onToggle(s.id) }, label = { Text(s.label) },
                modifier = if (glow != null) Modifier.glowing(glow) else Modifier,
                border = if (glow != null) BorderStroke(1.5.dp, glow) else FilterChipDefaults.filterChipBorder(enabled = true, selected = selected),
            )
        }
    }
    header?.invoke()
    val open = sections.firstOrNull { it.id == openId }
    Column(
        Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (open == null) Text("Choose a section above.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        else open.content(this)
    }
}

/** A slow pulse around a chip; a steady light when animations are off. It scrolls into view when it starts. */
@Composable
private fun Modifier.glowing(color: Color): Modifier {
    val moving = remember { ValueAnimator.areAnimatorsEnabled() }
    val pulse = if (moving) rememberInfiniteTransition(label = "glow").animateFloat(0.25f, 1f, infiniteRepeatable(tween(900), RepeatMode.Reverse), label = "glow") else remember { mutableFloatStateOf(0.8f) }
    val view = remember { BringIntoViewRequester() }
    LaunchedEffect(Unit) { view.bringIntoView() }
    return bringIntoViewRequester(view).semantics { stateDescription = "New" }.drawBehind {
        // The chip is drawn in the middle of a taller touch target.
        val top = (size.height - FilterChipDefaults.Height.toPx()) / 2
        val corner = 12.dp.toPx()
        drawRoundRect(color.copy(alpha = 0.22f * pulse.value), Offset(0f, top), Size(size.width, size.height - 2 * top), CornerRadius(corner))
        val ring = 1.5.dp.toPx()
        for (i in 0 until 4) {
            val out = ring * (i + 0.5f)
            drawRoundRect(
                color.copy(alpha = 0.55f * pulse.value * (1 - i / 4f)), Offset(-out, top - out),
                Size(size.width + 2 * out, size.height - 2 * top + 2 * out), CornerRadius(corner + out), Stroke(ring),
            )
        }
    }
}

@Composable
fun EngineHeader(score: Score?, depth: Int?, status: String, engineName: String = "Stockfish", enabled: Boolean? = null, onToggle: () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        if (enabled != null) Switch(checked = enabled, onCheckedChange = { onToggle() }, modifier = Modifier.semantics { contentDescription = "Engine analysis" })
        Spacer(Modifier.width(8.dp))
        Text(score?.label ?: "—", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        Spacer(Modifier.width(10.dp))
        Column {
            Text(engineName, style = MaterialTheme.typography.labelMedium)
            Text(if (depth == null) status else "Depth $depth${if (status.isNotEmpty()) " · $status" else ""}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** One row per principal variation; tap plays (Analyze) or previews (elsewhere); long-press previews. */
@Composable
fun PvLines(lines: List<Line>, loading: Boolean, onTap: (Line) -> Unit, modifier: Modifier = Modifier, selectedRank: Int? = null, max: Int = 3) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (loading && lines.isEmpty()) repeat(max) { Text("Analyzing line ${it + 1}…", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        lines.take(max).forEach { line ->
            Surface(
                onClick = { onTap(line) },
                shape = RoundedCornerShape(6.dp),
                color = ArrowColors.Engine.copy(alpha = if (line.rank == selectedRank) 0.5f else 0.2f).compositeOver(MaterialTheme.colorScheme.surfaceContainer),
            ) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Surface(shape = RoundedCornerShape(4.dp), color = if ((line.score.winPct) >= 50) Color(0xFFF2F0EA) else Color(0xFF2B2B33)) {
                        Text(line.score.label, style = MaterialTheme.typography.labelMedium, color = if (line.score.winPct >= 50) Color(0xFF2B2B33) else Color(0xFFF2F0EA), modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp))
                    }
                    Spacer(Modifier.width(8.dp))
                    Text(line.pvSan.firstOrNull() ?: line.move.san, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.width(6.dp))
                    Text(line.pvSan.drop(1).take(10).joinToString(" "), style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

/** A row of chips for picking one option. */
@Composable
fun <T> ChoiceChips(options: List<T>, selected: T, label: (T) -> String, onSelect: (T) -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    Row(modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        options.forEach { o -> FilterChip(selected = o == selected, enabled = enabled, onClick = { onSelect(o) }, label = { Text(label(o)) }) }
    }
}

/** A drop-down list with headings, for more options than fit in a row of chips. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun <T> Selector(title: String, groups: List<Pair<String, List<T>>>, selected: T, label: (T) -> String, onSelect: (T) -> Unit, modifier: Modifier = Modifier) {
    var open by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(open, { open = it }, modifier) {
        OutlinedTextField(
            value = label(selected), onValueChange = {}, readOnly = true, singleLine = true, label = { Text(title) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(open) },
            modifier = Modifier.menuAnchor(MenuAnchorType.PrimaryNotEditable).fillMaxWidth(),
        )
        ExposedDropdownMenu(open, { open = false }) {
            groups.forEach { (heading, options) ->
                Text(heading, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(start = 16.dp, top = 12.dp, bottom = 4.dp))
                options.forEach { o ->
                    DropdownMenuItem(
                        text = { Text(label(o), fontWeight = if (o == selected) FontWeight.SemiBold else null) },
                        onClick = { open = false; onSelect(o) },
                        modifier = if (o == selected) Modifier.background(MaterialTheme.colorScheme.secondaryContainer) else Modifier,
                    )
                }
            }
        }
    }
}

@Composable
fun LevelChips(level: Level, onLevel: (Level) -> Unit, enabled: Boolean = true) =
    ChoiceChips(Level.entries, level, { it.label }, onLevel, enabled = enabled)

@Composable
fun SectionTitle(text: String) = Text(text, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)

@Composable
fun Muted(text: String) = Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
fun ErrorText(text: String) = Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)

@Composable
fun NoticeBanner(text: String) {
    Surface(color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.fillMaxWidth()) {
        Text(text, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp))
    }
}

@Composable
fun ScrollPage(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        content = content,
    )
}
