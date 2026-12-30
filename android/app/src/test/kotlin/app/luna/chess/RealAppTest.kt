package app.luna.chess

import android.Manifest
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.luna.chess.core.ModelState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The app exactly as installed: LunaApplication, MainActivity, real services. Only the native programs are absent here. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-420dpi")
class RealAppTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private fun until(text: String) = ui.waitUntil(15_000) { ui.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }

    @Before fun pastTheLoadingScreen() {
        ui.waitUntil(15_000) { ui.onAllNodesWithContentDescription("Ask Luna").fetchSemanticsNodes().isNotEmpty() }
        ui.waitUntil(5_000) { ui.onAllNodesWithText("Waking Stockfish", substring = true).fetchSemanticsNodes().isEmpty() }
    }

    @Test fun startsWithoutAModelAndOffersIt() {
        val app = RuntimeEnvironment.getApplication() as LunaApplication
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        ui.waitUntil(15_000) { app.lunaModelStore.model.value.state == ModelState.MISSING }
        ui.onNodeWithContentDescription("Ask Luna").performClick()
        until("Get Luna's model"); ui.onNodeWithText("Get Luna's model").performClick()
        until("Look again")
        assertEquals(5_302_267_328L, app.lunaModelStore.model.value.info.sizeBytes)
        ui.onNodeWithText("Download").performClick()
        ui.waitUntil(15_000) { shadowOf(app).peekNextStartedService() != null || app.lunaModelStore.model.value.state == ModelState.FAILED }
        assertTrue(app.lunaModelStore.model.value.toString(), shadowOf(app).peekNextStartedService()?.component?.className?.endsWith("ModelDownloadService") == true)
    }

    @Test fun everyTabOpensOnAnEmptyDatabase() {
        for (tab in listOf("Games", "Openings", "Train", "Deck", "Guess", "Play", "Analyze")) { ui.onAllNodesWithText(tab).onLast().performClick(); ui.waitForIdle() }
    }
}
