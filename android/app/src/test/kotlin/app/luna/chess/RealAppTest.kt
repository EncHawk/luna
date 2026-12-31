package app.luna.chess

import android.Manifest
import android.app.NotificationManager
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.platform.app.InstrumentationRegistry
import app.luna.chess.core.ModelState
import app.luna.chess.services.AndroidDailyHost
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestName
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import java.io.File

private const val QUESTION = "Let Knightly work in the background?"

/** The app exactly as installed: LunaApplication, MainActivity, real services. Only the native programs are absent here. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-420dpi")
class RealAppTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    @get:Rule val name = TestName()
    private fun until(text: String) = ui.waitUntil(15_000) { ui.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }

    @Before fun pastTheLoadingScreen() {
        shadowOf(RuntimeEnvironment.getApplication().getSystemService(NotificationManager::class.java)).setNotificationsEnabled(false) // as on a new Android 13+
        until("Chess that learns from you")
        ui.waitUntil(5_000) { ui.onAllNodesWithText("Waking Stockfish", substring = true).fetchSemanticsNodes().isEmpty() }
        if (name.methodName.startsWith("theFirstStart")) return
        press("Skip"); until("Where do you play?"); press("Skip for now"); press("Not now")
        ui.waitUntil(15_000) { ui.onAllNodesWithContentDescription("Ask Luna").fetchSemanticsNodes().isNotEmpty() }
    }

    private fun press(text: String) { until(text); ui.onNodeWithText(text).performClick(); ui.waitForIdle() }
    /** Android's notification question comes first; the other one follows whatever the answer is. */
    private fun answerNotifications() {
        val app = shadowOf(RuntimeEnvironment.getApplication())
        assertEquals("android.content.pm.action.REQUEST_PERMISSIONS", app.nextStartedActivity.action); assertNull(app.peekNextStartedActivity())
        val question = shadowOf(ui.activity).lastRequestedPermission
        assertEquals(listOf(Manifest.permission.POST_NOTIFICATIONS), question.requestedPermissions.toList())
        ui.runOnUiThread { ui.activity.onRequestPermissionsResult(question.requestCode, question.requestedPermissions, intArrayOf(PackageManager.PERMISSION_DENIED)) }; ui.waitForIdle()
    }
    private fun asked() = ui.onAllNodesWithText(QUESTION).fetchSemanticsNodes().isNotEmpty()
    private fun reopen() { ui.activityRule.scenario.recreate(); ui.waitUntil(15_000) { ui.onAllNodesWithContentDescription("Ask Luna").fetchSemanticsNodes().isNotEmpty() }; ui.waitForIdle() }

    @Test fun theFirstStartEndsWithTheBackgroundQuestion() {
        shot("first-start"); assertFalse("the cards ask it", asked())
        press("Let's go"); repeat(6) { press("Next") }; until("Where do you play?")
        ui.activityRule.scenario.recreate(); until("Where do you play?") // turning the phone keeps the card
        press("Skip for now"); press("Allow in the background"); answerNotifications()
        val question = shadowOf(RuntimeEnvironment.getApplication()).nextStartedActivity
        assertEquals("android.settings.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS", question.action); assertEquals("package:app.luna.chess", question.dataString)
        reopen(); assertFalse("only once", asked())
    }

    /** Somebody who has seen the cards but never got the question. */
    @Test fun whoSkipsTheCardsIsAskedInTheApp() {
        val kept = RuntimeEnvironment.getApplication().noBackupFilesDir
        assertTrue(File(kept, "welcome-seen").exists()); assertTrue(File(kept, "background-asked").delete())
        reopen(); until(QUESTION)
        ui.onNodeWithText("Allow").performClick(); ui.waitForIdle(); answerNotifications()
        assertEquals("android.settings.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS", shadowOf(RuntimeEnvironment.getApplication()).nextStartedActivity.action)
        assertFalse(asked()); reopen(); assertFalse("only once", asked())
    }

    /** The tap on "3 new puzzles to solve", from another tab. */
    @Test fun theReminderOpensThePuzzlesAndGoesAway() {
        val app = RuntimeEnvironment.getApplication(); val notifications = app.getSystemService(NotificationManager::class.java)
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS); shadowOf(notifications).setNotificationsEnabled(true)
        AndroidDailyHost(app).puzzlesReady(3); assertEquals(1, shadowOf(notifications).size())
        val tap = shadowOf(shadowOf(notifications).allNotifications.single().contentIntent).savedIntent
        ui.runOnUiThread { InstrumentationRegistry.getInstrumentation().callActivityOnNewIntent(ui.activity, tap) }
        until("Daily puzzles"); ui.waitForIdle(); assertEquals("they are seen now", 0, shadowOf(notifications).size())
    }

    @Test fun notNowIsAnAnswerToo() {
        assertNull(shadowOf(RuntimeEnvironment.getApplication()).nextStartedActivity)
        assertFalse(asked()); reopen(); assertFalse(asked())
    }

    private fun shot(name: String) {
        val dir = File(System.getProperty("luna.screenshots") ?: return).apply { mkdirs() }
        val root = ui.activity.window.decorView
        val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap); root.draw(canvas)
        ShadowDialog.getLatestDialog()?.window?.decorView?.let { d -> canvas.translate((root.width - d.width) / 2f, (root.height - d.height) / 2f); d.draw(canvas) }
        File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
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
