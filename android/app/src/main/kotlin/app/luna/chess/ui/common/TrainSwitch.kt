@file:OptIn(ExperimentalMaterial3Api::class)

package app.luna.chess.ui.common

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.luna.chess.nav.DestId
import app.luna.chess.nav.LunaNavigator

private val PARTS = listOf(DestId.DAILY to "Daily", DestId.TRAIN to "Deck")

/** The two parts of the Train tab; in a guess round neither is selected, and both lead out of it. 44 dp high, no more: every line above the board pushes the tools off small phones. */
@Composable
fun TrainSwitch(current: DestId, nav: LunaNavigator) {
    CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 44.dp) {
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
            PARTS.forEachIndexed { i, (dest, label) ->
                SegmentedButton(selected = dest == current, onClick = { if (dest != current) nav.open(dest) }, shape = SegmentedButtonDefaults.itemShape(i, PARTS.size), icon = {}) { Text(label, maxLines = 1) }
            }
        }
    }
}
