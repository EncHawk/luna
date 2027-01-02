package app.luna.chess

import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.toArgb
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.luna.chess.di.AppContainer
import app.luna.chess.di.LocalAppContainer
import app.luna.chess.nav.LunaApp
import app.luna.chess.ui.daily.BackgroundQuestion
import app.luna.chess.ui.loading.LoadingGate
import app.luna.chess.ui.theme.LunaTheme
import app.luna.chess.ui.theme.isDark
import app.luna.chess.ui.welcome.WelcomeGate

class MainActivity : ComponentActivity() {
    private val container: AppContainer get() = (application as LunaApplication).container

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val night = SystemBarStyle.dark(Color.TRANSPARENT)
        enableEdgeToEdge(night, night) // light status icons on the loading screen
        if (savedInstanceState == null) receive(intent)
        setContent {
            val settings by container.settings.settings.collectAsStateWithLifecycle()
            CompositionLocalProvider(LocalAppContainer provides container) {
                LunaTheme(settings.theme) {
                    var started by remember { mutableStateOf(false) }
                    var welcoming by remember { mutableStateOf<Boolean?>(null) } // null until it is known
                    val dark = isDark(settings.theme) && welcoming != true // the welcome cards are always white
                    val background = if (welcoming == true) Color.WHITE else MaterialTheme.colorScheme.background.toArgb()
                    LaunchedEffect(started, dark, background) {
                        if (!started) return@LaunchedEffect
                        val bars = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { dark }
                        enableEdgeToEdge(bars, bars)
                        window.setBackgroundDrawable(ColorDrawable(background)) // the start-up colour would show behind the keyboard
                    }
                    LoadingGate(container.startup, onDone = { started = true }) { WelcomeGate(onShown = { welcoming = it }) { LunaApp() } }
                    if (started && welcoming == false) BackgroundQuestion() // new players meet it on the last welcome card
                }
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
        if (intent?.action == PUZZLES) container.inbox.askForPuzzles()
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

    companion object {
        /** The reminder was tapped: open the daily puzzles. */
        const val PUZZLES = "app.luna.chess.PUZZLES"
        private const val MAX_PGN_BYTES = 1024 * 1024
    }
}
