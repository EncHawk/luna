package app.luna.chess

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.luna.chess.di.AppContainer
import app.luna.chess.di.LocalAppContainer
import app.luna.chess.nav.LunaApp
import app.luna.chess.ui.theme.LunaTheme

class MainActivity : ComponentActivity() {
    private val container: AppContainer get() = (application as LunaApplication).container

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) receive(intent)
        setContent {
            val settings by container.settings.settings.collectAsStateWithLifecycle()
            CompositionLocalProvider(LocalAppContainer provides container) {
                LunaTheme(settings.theme) { LunaApp() }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        receive(intent)
    }

    /**
     * Games shared to Luna (SPEC-ANDROID D6: no network, so games arrive by share sheet, file or paste).
     * Text goes straight to the inbox; a shared or opened file is read up to 1 MB like the web dialog.
     */
    private fun receive(intent: Intent?) {
        val text = when (intent?.action) {
            Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT) ?: streamOf(intent)?.let(::read)
            Intent.ACTION_VIEW -> intent.data?.let(::read)
            else -> null
        }
        if (!text.isNullOrBlank()) container.inbox.put(text)
    }

    @Suppress("DEPRECATION")
    private fun streamOf(intent: Intent): Uri? =
        if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        else intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)

    private fun read(uri: Uri): String? = runCatching {
        contentResolver.openInputStream(uri)?.use { input ->
            val bytes = input.readNBytesCompat(MAX_PGN_BYTES + 1)
            if (bytes.size > MAX_PGN_BYTES) null else bytes.decodeToString()
        }
    }.getOrNull()

    private fun java.io.InputStream.readNBytesCompat(limit: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(8192)
        while (out.size() < limit) {
            val n = this.read(buf, 0, minOf(buf.size, limit - out.size()))
            if (n < 0) break
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    private companion object {
        const val MAX_PGN_BYTES = 1024 * 1024
    }
}
