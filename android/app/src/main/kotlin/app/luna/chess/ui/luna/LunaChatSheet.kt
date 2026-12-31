@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package app.luna.chess.ui.luna

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.luna.chess.core.BoardPrefs
import app.luna.chess.core.ChessGame
import app.luna.chess.core.LunaMoveLink
import app.luna.chess.core.ModelState
import app.luna.chess.core.model.PositionView
import app.luna.chess.core.model.Side
import app.luna.chess.di.LocalAppContainer
import app.luna.chess.di.LunaReports
import app.luna.chess.ui.board.ChessBoard
import app.luna.chess.ui.common.ErrorText
import app.luna.chess.ui.common.LunaIcons
import app.luna.chess.ui.common.Muted

/** The conversation with Luna, over any board screen. [topic] is what this screen would ask first. */
@Composable
fun LunaChatSheet(chat: LunaChat, orientation: Side, board: BoardPrefs, onModel: () -> Unit, onDismiss: () -> Unit, topic: LunaTopic? = null) {
    val s by chat.state.collectAsStateWithLifecycle()
    val container = LocalAppContainer.current
    val model by container.models.model.collectAsStateWithLifecycle()
    val online by container.online.collectAsStateWithLifecycle()
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().heightIn(max = 620.dp).padding(horizontal = 16.dp).navigationBarsPadding().imePadding(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(LunaIcons.Luna, null, tint = MaterialTheme.colorScheme.primary)
                Text("Luna", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                if (s.busy) TextButton(onClick = chat::stop) { Text("Stop") }
                else if (s.messages.isNotEmpty()) TextButton(onClick = chat::clear) { Text("New chat") }
            }
            s.brief?.let { Muted((if (s.beforeMove) "Before the move · " else "") + it) }

            if ((!container.cloud || !online) && model.state != ModelState.READY && s.messages.isEmpty()) {
                Text(
                    when (model.state) {
                        ModelState.CHECKING, ModelState.VERIFYING -> "Checking Luna's model…"
                        ModelState.DOWNLOADING, ModelState.WAITING -> "Luna is downloading: ${(model.fraction * 100).toInt()}%. You can keep playing meanwhile."
                        else -> if (container.cloud) "Luna needs the internet. To talk to Luna offline too, download its model once (${"%.1f".format(model.info.sizeBytes / 1e9)} GB)." else "Luna runs on this phone and needs its model file once (${"%.1f".format(model.info.sizeBytes / 1e9)} GB)."
                    },
                )
                Button(onClick = onModel) { Text(if (model.busy) "Show progress" else "Get Luna's model") }
            } else {
                Conversation(s, chat, container.reports, container.chess, orientation, board, Modifier.weight(1f, fill = false))
                if (!s.busy) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (topic != null && !s.asked(topic)) AssistChip(onClick = { chat.ask(topic) }, label = { Text(topic.label) })
                    if (s.messages.isEmpty()) {
                        AssistChip(onClick = chat::explainPosition, label = { Text("Explain this position") })
                        LunaChat.SUGGESTIONS.forEach { q -> AssistChip(onClick = { chat.ask(q) }, label = { Text(q) }) }
                    }
                }
                AskField(s.busy, chat::ask)
            }
        }
    }
}

@Composable
private fun AskField(busy: Boolean, onAsk: (String) -> Unit) {
    var draft by remember { mutableStateOf("") }
    fun send() { if (!busy && draft.isNotBlank()) { onAsk(draft); draft = "" } }
    Row(Modifier.padding(bottom = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            draft, { draft = it.take(500) }, placeholder = { Text("Ask Luna about this position…") }, shape = RoundedCornerShape(18.dp), maxLines = 3,
            modifier = Modifier.weight(1f), keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send), keyboardActions = KeyboardActions(onSend = { send() }),
        )
        FilledIconButton(onClick = ::send, enabled = !busy && draft.isNotBlank()) { Icon(LunaIcons.Send, "Ask", Modifier.size(20.dp)) }
    }
}

@Composable
private fun Conversation(s: ChatUi, chat: LunaChat, reports: LunaReports?, chess: ChessGame, orientation: Side, board: BoardPrefs, modifier: Modifier) {
    val scroll = rememberScrollState()
    var open by remember { mutableStateOf<Pair<Int, LunaMoveLink>?>(null) }
    LaunchedEffect(s.messages.size) { open = null }
    LaunchedEffect(s.messages, s.status, s.error) { scroll.animateScrollTo(scroll.maxValue) }
    Column(modifier.fillMaxWidth().verticalScroll(scroll), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (s.messages.isEmpty() && s.error == null) Muted("Ask Luna what is going on. Tap any move Luna names to see it on a small board.")
        s.messages.forEachIndexed { i, m ->
            when (m.by) {
                Speaker.PLAYER -> Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
                    Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = RoundedCornerShape(16.dp), modifier = Modifier.widthIn(max = 300.dp)) {
                        Text(m.text, Modifier.padding(horizontal = 12.dp, vertical = 8.dp), color = MaterialTheme.colorScheme.onPrimaryContainer)
                    }
                }
                Speaker.NOTE -> Muted(m.text)
                Speaker.LUNA -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    m.tools.forEach { t -> Muted((if (t.line.isEmpty()) "Checked the position" else "Checked ${t.line}") + (t.problem?.let { " · $it" } ?: "")) }
                    if (m.text.isNotEmpty()) Text(linked(m) { link -> open = if (open?.second == link) null else i to link }, style = MaterialTheme.typography.bodyLarge)
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Box(Modifier.weight(1f)) { m.check?.let { c -> CheckBadge(c.ok, c.reasons) } }
                        if (reports != null && !m.streaming && m.text.isNotBlank()) ReportAnswer(reports, m.text, s.messages.take(i).lastOrNull { it.by == Speaker.PLAYER }?.text, chat.fen)
                    }
                    open?.takeIf { it.first == i }?.let { (_, link) -> LineBoard(link, chess, orientation, board) { open = null } }
                }
            }
        }
        s.status?.let { Muted(it) }
        s.error?.let { ErrorText(it); TextButton(onClick = chat::retry) { Text("Try again") } }
    }
}

@Composable
private fun linked(m: ChatMessage, onLink: (LunaMoveLink) -> Unit): AnnotatedString {
    val style = TextLinkStyles(SpanStyle(color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold))
    return buildAnnotatedString {
        var at = 0
        for (link in m.links.sortedBy { it.start }) {
            if (link.start < at || link.end > m.text.length) continue
            append(m.text.substring(at, link.start))
            withLink(LinkAnnotation.Clickable("move", style) { onLink(link) }) { append(m.text.substring(link.start, link.end)) }
            at = link.end
        }
        append(m.text.substring(at))
        if (m.streaming) append(" ▍")
    }
}

/** Every move, square and evaluation was compared with the engine; the reasoning between them is Luna's own. */
@Composable
private fun CheckBadge(ok: Boolean, reasons: List<String>) {
    var why by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        val tone = if (ok) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.error
        Icon(if (ok) LunaIcons.Check else LunaIcons.Warning, null, Modifier.size(14.dp), tint = tone)
        if (ok) Text("moves verified", style = MaterialTheme.typography.labelSmall, color = tone)
        else TextButton(onClick = { why = !why }) { Text("${reasons.size} unverified", style = MaterialTheme.typography.labelSmall, color = tone) }
    }
    if (why) reasons.forEach { Muted("• $it") }
}

/** The line a named move starts, one ply at a time. */
@Composable
private fun LineBoard(link: LunaMoveLink, chess: ChessGame, orientation: Side, prefs: BoardPrefs, onClose: () -> Unit) {
    val views = remember(link) {
        buildList<PositionView> {
            add(chess.view(link.fenBefore))
            for (uci in link.lineUci) add(chess.play(last().fen, uci) ?: break)
        }
    }
    var ply by remember(link) { mutableIntStateOf(minOf(1, views.lastIndex)) }
    Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = RoundedCornerShape(16.dp)) {
        Column(Modifier.padding(10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.size(240.dp).clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surface)) {
                ChessBoard(views[ply], orientation, prefs = prefs.copy(sounds = false))
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { ply-- }, enabled = ply > 0) { Icon(LunaIcons.Prev, "Previous move of the line", Modifier.size(20.dp)) }
                Text(link.lineSan.getOrNull(ply - 1) ?: "Before ${link.san}", fontWeight = FontWeight.Bold)
                IconButton(onClick = { ply++ }, enabled = ply < views.lastIndex) { Icon(LunaIcons.Next, "Next move of the line", Modifier.size(20.dp)) }
                IconButton(onClick = onClose) { Icon(LunaIcons.Close, "Close the small board", Modifier.size(18.dp)) }
            }
        }
    }
}
