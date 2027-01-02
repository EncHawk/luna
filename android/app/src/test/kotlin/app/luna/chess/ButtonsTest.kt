package app.luna.chess

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import app.luna.chess.ui.common.AssistChip
import app.luna.chess.ui.common.Button
import app.luna.chess.ui.common.ButtonRow
import app.luna.chess.ui.common.FilterChip
import app.luna.chess.ui.common.OutlinedButton
import app.luna.chess.ui.common.SegmentedButton
import app.luna.chess.ui.common.TextButton
import app.luna.chess.ui.theme.LunaTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** No label of a button or a chip ever wraps. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w411dp-h891dp-420dpi")
class ButtonsTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    private fun label(text: String) = ui.onNodeWithText(text, useUnmergedTree = true)
    private fun SemanticsNodeInteraction.layout(): TextLayoutResult =
        ArrayList<TextLayoutResult>().also { fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!(it) }.single()

    @Test fun labelsStayOnOneLineHoweverNarrow() {
        val labels = listOf("Review this game", "Delete the partial file", "Start a new game", "Explain this position", "What's the plan here?", "You play White", "You play Black")
        ui.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 1.6f)) {
                LunaTheme {
                    Column(Modifier.width(140.dp)) {
                        Button(onClick = {}) { Text(labels[0]) }
                        OutlinedButton(onClick = {}) { Text(labels[1]) }
                        TextButton(onClick = {}) { Text(labels[2]) }
                        FilterChip(selected = false, onClick = {}, label = { Text(labels[3]) })
                        AssistChip(onClick = {}, label = { Text(labels[4]) })
                        SingleChoiceSegmentedButtonRow {
                            labels.takeLast(2).forEachIndexed { i, l -> SegmentedButton(i == 0, {}, SegmentedButtonDefaults.itemShape(i, 2), icon = {}) { Text(l) } }
                        }
                    }
                }
            }
        }
        for (l in labels) {
            val text = label(l).layout()
            assertEquals(l, 1, text.lineCount)
            assertTrue("$l is whole", !text.hasVisualOverflow)
            // Shrunk as a whole, not cut off at the side.
            val seen = label(l).fetchSemanticsNode().boundsInRoot
            assertTrue("$l fits", seen.width <= 140 * ui.density.density)
            assertEquals(l, text.size.width / text.size.height.toFloat(), seen.width / seen.height, 0.15f)
        }
    }

    @Test fun aLabelOfAnyLengthEndsInAnEllipsis() {
        val title = "My very long study of the Sicilian Najdorf with every line I have ever seen in it"
        ui.setContent { LunaTheme { Column(Modifier.width(200.dp)) { FilterChip(false, {}, { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) }) } } }
        val text = label(title).layout()
        assertEquals(1, text.lineCount)
        assertTrue(text.isLineEllipsized(0))
        // Still readable: no smaller than three quarters.
        assertTrue(label(title).fetchSemanticsNode().boundsInRoot.height >= text.size.height * 0.74f)
    }

    @Test fun aButtonWithoutRoomGoesToTheNextLineInFullSize() {
        ui.setContent { LunaTheme { ButtonRow(Modifier.width(300.dp)) { for (l in listOf("Review this game", "Ask Luna", "New game")) Button(onClick = {}) { Text(l) } } } }
        val (review, ask, new) = listOf("Review this game", "Ask Luna", "New game").map { label(it).getUnclippedBoundsInRoot() }
        assertEquals(review.top, ask.top)
        assertTrue(new.top >= ask.bottom)
        assertEquals(ask.height, new.height)
    }

    @Test fun everyScreenUsesThem() {
        val own = listOf("Button", "ElevatedButton", "FilledTonalButton", "OutlinedButton", "TextButton", "ExtendedFloatingActionButton", "AssistChip", "ElevatedAssistChip", "FilterChip", "ElevatedFilterChip", "InputChip", "SuggestionChip", "ElevatedSuggestionChip", "SegmentedButton")
        val material = Regex("""androidx\.compose\.material3\.(\*|(${own.joinToString("|")})\b)""")
        val sources = File("src/main/kotlin").walk().filter { it.extension == "kt" && it.name != "Buttons.kt" }.toList()
        assertTrue(sources.size > 50)
        assertEquals("Import these from app.luna.chess.ui.common instead, where labels never wrap", emptyList<String>(), sources.flatMap { f -> material.findAll(f.readText()).map { "${f.name}: ${it.value}" } })
    }
}
