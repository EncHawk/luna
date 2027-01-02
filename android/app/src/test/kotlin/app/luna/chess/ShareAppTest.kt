package app.luna.chess

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import app.luna.chess.ui.settings.canShareApp
import app.luna.chess.ui.settings.shareAppIntent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ShareAppTest {
    private val app = RuntimeEnvironment.getApplication()

    @Test fun `shares the installed APK under a readable name`() {
        app.applicationInfo.sourceDir = "/data/app/~~x==/app.luna.chess-y==/base.apk"
        @Suppress("DEPRECATION") val send = shareAppIntent(app).getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
        assertEquals("application/vnd.android.package-archive", send.type)
        assertTrue(send.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        @Suppress("DEPRECATION") val uri = send.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)!!
        assertEquals("app.luna.chess.share", uri.authority)
        app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)!!.use {
            assertTrue(it.moveToFirst())
            assertTrue(it.getString(0), Regex("Knightly-.+\\.apk").matches(it.getString(0)))
        }
    }

    @Test fun `a split installation is not offered`() {
        app.applicationInfo.splitSourceDirs = null
        assertTrue(canShareApp(app))
        app.applicationInfo.splitSourceDirs = arrayOf("/data/app/x/split_config.apk")
        assertFalse(canShareApp(app))
    }
}
