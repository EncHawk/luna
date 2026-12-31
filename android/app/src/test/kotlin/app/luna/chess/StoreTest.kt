package app.luna.chess

import android.Manifest
import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import app.luna.chess.core.ModelState
import app.luna.chess.core.ThemeMode
import app.luna.chess.core.fake.FakeLuna
import app.luna.chess.core.fake.FakeModelStore
import app.luna.chess.di.AppContainer
import app.luna.chess.di.ChessBinding
import app.luna.chess.di.FakeAppContainer
import app.luna.chess.di.LocalAppContainer
import app.luna.chess.di.LunaReport
import app.luna.chess.di.LunaReports
import app.luna.chess.nav.LunaApp
import app.luna.chess.ui.daily.BackgroundWork
import app.luna.chess.ui.settings.Inside
import app.luna.chess.ui.theme.LunaTheme
import app.luna.chess.ui.welcome.WelcomeCard
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

/** What Google Play asks for: reporting Luna's answers, the licences, and no question for a permission its build lacks. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w411dp-h891dp-420dpi")
class StoreTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()
    private val app get() = RuntimeEnvironment.getApplication()
    @After fun back() { Store.play = false }

    private fun shot(name: String) {
        ui.waitForIdle()
        val dir = File(System.getProperty("luna.screenshots") ?: return).apply { mkdirs() }
        val view = ui.activity.window.decorView
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        fun draw(v: View) { v.draw(canvas) }
        draw(view)
        ShadowDialog.getLatestDialog()?.takeIf { it.isShowing }?.window?.decorView?.let(::draw)
        File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
    private fun count(text: String) = ui.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().size
    private fun until(text: String) = ui.waitUntil(10_000) { count(text) > 0 }
    private fun open(reports: LunaReports? = null, model: ModelState = ModelState.MISSING) {
        val fake = FakeAppContainer(FakeLuna(Dispatchers.Main, stepMillis = 0), chessBinding = ChessBinding.COACH)
        val container = object : AppContainer by fake { override val models = FakeModelStore(stepMillis = 0, initial = model); override val cloud = true; override val reports = reports }
        ui.setContent { CompositionLocalProvider(LocalAppContainer provides container) { LunaTheme(ThemeMode.LIGHT) { LunaApp() } } }
        until("Depth 18")
    }

    @Test fun anAnswerCanBeReported() {
        val sent = mutableListOf<LunaReport>(); var offline = true
        open({ r -> if (offline) throw IOException("No internet connection. Luna needs it."); sent += r })
        ui.onNodeWithContentDescription("Ask Luna").performClick()
        until("What's the plan here?"); assertEquals("nothing to report yet", 0, count("Report"))
        ui.onNodeWithText("What's the plan here?").performClick()
        until("moves verified"); ui.onNodeWithText("Report").performClick()
        until("Report this answer?"); ui.onNodeWithText("Send").assertIsNotEnabled()
        ui.onNodeWithText("It is offensive or hurtful").performClick(); shot("report")
        ui.onNodeWithText("Send").performClick(); until("No internet connection"); assertTrue(sent.isEmpty())
        offline = false
        ui.onNodeWithText("Send").performClick(); until("Reported. Thank you.")
        val r = sent.single()
        assertEquals("offensive", r.reason); assertEquals("What's the plan here?", r.question)
        assertTrue(r.answer.isNotBlank()); assertTrue("${r.fen}", " w " in r.fen!! || " b " in r.fen)
        assertEquals(0, count("Report this answer?"))
    }

    @Test fun withoutTheCloudThereIsNobodyToReportTo() {
        open(reports = null)
        ui.onNodeWithContentDescription("Ask Luna").performClick()
        until("What's the plan here?"); ui.onNodeWithText("What's the plan here?").performClick()
        until("moves verified"); assertEquals(0, count("Report"))
    }

    @Test fun aboutShowsEveryLicence() {
        open()
        ui.onNodeWithContentDescription("Settings").performClick(); until("Analysis depth")
        ui.onNodeWithText("About & licences").performScrollTo().performClick(); until("Knightly ${BuildConfig.VERSION_NAME}")
        listOf("Privacy policy", "Source code of this version", "What is inside").forEach { ui.onNodeWithText(it).performScrollTo() }
        ui.onNodeWithText("Privacy policy").performScrollTo(); shot("about")
        for (w in Inside.entries) assertTrue(w.file, app.assets.open("licenses/${w.file}").bufferedReader().readText().length > 900)
        ui.onNodeWithText("llama.cpp").performScrollTo().performClick(); until("The ggml authors")
        ui.onNodeWithText("Privacy policy").performScrollTo().performClick()
        assertEquals(Store.PRIVACY, shadowOf(ui.activity).nextStartedActivity.dataString)
        assertTrue(Store.PRIVACY, "/v${BuildConfig.VERSION_NAME}/" in Store.PRIVACY)
    }

    @Test fun onPlayNothingAsksForAPermissionItsBuildLacks() {
        Store.play = true
        assertFalse(BackgroundWork.canAsk(app))
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        assertFalse("notifications are on, so there is nothing to ask", BackgroundWork.shouldAsk(app))
        open()
        ui.onNodeWithContentDescription("Settings").performClick(); until("Analysis depth")
        ui.onNodeWithText("Share Knightly").performScrollTo(); until("the link to Google Play")
        ui.onNodeWithText("Share Knightly").performClick()
        @Suppress("DEPRECATION") val send = shadowOf(ui.activity).nextStartedActivity.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
        assertEquals("text/plain", send.type); assertTrue(Store.LISTING in send.getStringExtra(Intent.EXTRA_TEXT)!!)
        ui.onNodeWithText("Luna model").performScrollTo().performClick(); until("Already have the file?")
        assertEquals(0, count("Allow file access"))
    }

    @Test fun elsewhereBothAreStillOffered() {
        assertTrue(BackgroundWork.canAsk(app)); assertTrue(BackgroundWork.shouldAsk(app))
        open()
        ui.onNodeWithContentDescription("Settings").performClick(); until("Analysis depth")
        ui.onNodeWithText("Luna model").performScrollTo().performClick(); until("Allow file access")
        assertTrue("confirm" in WelcomeCard.WATCH.text)
    }
}
