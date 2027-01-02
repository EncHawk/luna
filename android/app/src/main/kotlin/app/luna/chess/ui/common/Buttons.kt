@file:OptIn(ExperimentalLayoutApi::class)

package app.luna.chess.ui.common

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRowScope
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import androidx.compose.material3.AssistChip as MaterialAssistChip
import androidx.compose.material3.Button as MaterialButton
import androidx.compose.material3.ExtendedFloatingActionButton as MaterialExtendedFloatingActionButton
import androidx.compose.material3.FilterChip as MaterialFilterChip
import androidx.compose.material3.OutlinedButton as MaterialOutlinedButton
import androidx.compose.material3.SegmentedButton as MaterialSegmentedButton
import androidx.compose.material3.TextButton as MaterialTextButton

// Material's buttons and chips, with a label that always stays on one line. The app uses these and not Material's own
// (ButtonsTest checks that), and puts buttons that stand side by side in a ButtonRow.

/** Buttons side by side. One that has no room left goes to the next line as a whole instead of being squeezed. */
@Composable
fun ButtonRow(modifier: Modifier = Modifier, content: @Composable () -> Unit) =
    FlowRow(modifier, horizontalArrangement = Arrangement.spacedBy(6.dp)) { content() }

@Composable
fun Button(
    onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, colors: ButtonColors = ButtonDefaults.buttonColors(),
    contentPadding: PaddingValues = ButtonDefaults.ContentPadding, content: @Composable RowScope.() -> Unit,
) = MaterialButton(onClick, modifier, enabled, colors = colors, contentPadding = contentPadding) { OneLine(content) }

@Composable
fun OutlinedButton(
    onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
    contentPadding: PaddingValues = ButtonDefaults.ContentPadding, content: @Composable RowScope.() -> Unit,
) = MaterialOutlinedButton(onClick, modifier, enabled, contentPadding = contentPadding) { OneLine(content) }

@Composable
fun TextButton(
    onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, content: @Composable RowScope.() -> Unit,
) = MaterialTextButton(onClick, modifier, enabled) { OneLine(content) }

@Composable
fun ExtendedFloatingActionButton(text: @Composable () -> Unit, icon: @Composable () -> Unit, onClick: () -> Unit, modifier: Modifier = Modifier) =
    MaterialExtendedFloatingActionButton(text = { OneLine { text() } }, icon = icon, onClick = onClick, modifier = modifier)

@Composable
fun FilterChip(
    selected: Boolean, onClick: () -> Unit, label: @Composable () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
    border: BorderStroke? = FilterChipDefaults.filterChipBorder(enabled, selected),
) = MaterialFilterChip(selected, onClick, { OneLine { label() } }, modifier, enabled, border = border)

@Composable
fun AssistChip(onClick: () -> Unit, label: @Composable () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) =
    MaterialAssistChip(onClick, { OneLine { label() } }, modifier, enabled)

@Composable
fun SingleChoiceSegmentedButtonRowScope.SegmentedButton(
    selected: Boolean, onClick: () -> Unit, shape: Shape, modifier: Modifier = Modifier, enabled: Boolean = true,
    icon: @Composable () -> Unit = { SegmentedButtonDefaults.Icon(selected) }, label: @Composable () -> Unit,
) = MaterialSegmentedButton(selected, onClick, shape, modifier, enabled, icon = icon) { OneLine { label() } }

/** For a label in a part of Material that has no version here, such as the bottom bar. */
@Composable
internal fun OneLine(content: @Composable RowScope.() -> Unit) = Row(Modifier.oneLine(), Arrangement.Center, Alignment.CenterVertically, content)

/** Below this share of its size a label is hard to read. */
private const val SMALLEST = 0.75f

/**
 * Lays the label out as wide as one line needs and shrinks it when the button is narrower, as with large text on a small
 * phone. A label of any length (a name someone typed) asks for `maxLines = 1` and an ellipsis, and is cut at [SMALLEST].
 */
private fun Modifier.oneLine() = layout { label, constraints ->
    val room = constraints.maxWidth
    val line = label.maxIntrinsicWidth(Constraints.Infinity)
    val readable = if (room == Constraints.Infinity) room else (room / SMALLEST).toInt()
    val cut = line > readable && label.maxIntrinsicHeight(readable) <= label.maxIntrinsicHeight(line)
    val placeable = label.measure(Constraints(maxWidth = if (cut) readable else line))
    val scale = if (placeable.width > room) room / placeable.width.toFloat() else 1f
    layout((placeable.width * scale).roundToInt(), (placeable.height * scale).roundToInt()) {
        if (scale == 1f) placeable.place(0, 0)
        else placeable.placeWithLayer(0, 0) { scaleX = scale; scaleY = scale; transformOrigin = TransformOrigin(0f, 0f) }
    }
}
