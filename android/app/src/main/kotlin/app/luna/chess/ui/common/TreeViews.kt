package app.luna.chess.ui.common

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.luna.chess.core.model.Side
import app.luna.chess.core.tree.MoveTree

/** The strip shows the current line: the path to the selected move plus its main continuation. */
fun treeStrip(tree: MoveTree, current: Int): List<StripMove> =
    tree.lineThrough(current).mapIndexed { i, id ->
        val n = tree.node(id)
        StripMove(
            key = id,
            number = if (n.side == Side.WHITE) "${n.moveNumber}." else if (i == 0) "${n.moveNumber}…" else null,
            san = n.san,
            glyph = n.nags.firstOrNull()?.glyph ?: "",
            selected = id == current,
            hasAlternatives = tree.siblings(id).size > 1,
            sideLine = !tree.isMainline(id),
        )
    }

private sealed interface TreeToken {
    data class MoveTok(val id: Int, val text: String, val sideLine: Boolean) : TreeToken
    data class Text(val text: String) : TreeToken
}

private fun tokens(tree: MoveTree): List<TreeToken> {
    val out = ArrayList<TreeToken>()
    fun label(id: Int, force: Boolean): String {
        val n = tree.node(id)
        val num = if (n.side == Side.WHITE) "${n.moveNumber}. " else if (force) "${n.moveNumber}… " else ""
        return num + n.san + (n.nags.firstOrNull()?.glyph ?: "")
    }
    fun emit(from: Int, startForced: Boolean, depth: Int) {
        var parent = from
        var force = startForced
        while (true) {
            val kids = tree.node(parent).children
            if (kids.isEmpty()) return
            val main = kids.first()
            out += TreeToken.MoveTok(main, label(main, force), depth > 0)
            tree.node(main).comment?.let { out += TreeToken.Text("{$it}") }
            force = tree.node(main).comment != null
            for (alt in kids.drop(1)) {
                out += TreeToken.Text("(")
                out += TreeToken.MoveTok(alt, label(alt, true), true)
                tree.node(alt).comment?.let { out += TreeToken.Text("{$it}") }
                emit(alt, tree.node(alt).comment != null, depth + 1)
                out += TreeToken.Text(")")
                force = true
            }
            parent = main
        }
    }
    emit(MoveTree.ROOT, true, 0)
    return out
}

/** Full move tree with variations in parentheses and comments in braces; tap any move to jump to it. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TreeMoves(tree: MoveTree, current: Int, onSelect: (Int) -> Unit) {
    val list = tokens(tree)
    if (list.isEmpty()) { Muted("Your moves will appear here."); return }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(2.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        list.forEach { t ->
            when (t) {
                is TreeToken.Text -> Text(t.text, style = MaterialTheme.typography.bodySmall, fontStyle = FontStyle.Italic, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 3.dp))
                is TreeToken.MoveTok -> Surface(
                    onClick = { onSelect(t.id) },
                    shape = RoundedCornerShape(4.dp),
                    color = if (t.id == current) MaterialTheme.colorScheme.primary else Color.Transparent,
                ) {
                    Text(
                        t.text, style = MaterialTheme.typography.bodyMedium,
                        fontWeight = if (t.sideLine) FontWeight.Normal else FontWeight.SemiBold,
                        color = if (t.id == current) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(horizontal = 3.dp, vertical = 2.dp),
                    )
                }
            }
        }
    }
}
