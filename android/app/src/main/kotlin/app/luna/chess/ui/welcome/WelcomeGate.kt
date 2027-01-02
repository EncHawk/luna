package app.luna.chess.ui.welcome

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import app.luna.chess.di.AppContainer
import app.luna.chess.di.LocalAppContainer
import app.luna.chess.di.lunaViewModel
import java.io.File

internal object Welcome {
    /** Not in Android's backup, so a new install starts with the cards. 0.7.0 wrote "welcomed" for players who never saw them. */
    private fun mark(context: Context) = File(context.noBackupFilesDir, "welcome-seen")
    fun seen(context: Context) { runCatching { mark(context).createNewFile() } }

    /**
     * Once on every install, also for players whose names came back from a backup or who updated: they see their names
     * on the cards. A game shared to Knightly comes first, and the cards the next time.
     */
    fun due(context: Context, c: AppContainer): Boolean = !mark(context).exists() && c.inbox.pgn.value == null
}

/** The welcome cards the first time, then the app. [onShown] says which of them is on the screen. */
@Composable
fun WelcomeGate(onShown: (Boolean) -> Unit = {}, content: @Composable () -> Unit) {
    val context = LocalContext.current
    val container = LocalAppContainer.current
    var cards by rememberSaveable { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(cards) { val now = cards; if (now == null) cards = Welcome.due(context, container) else onShown(now) }
    when (cards) {
        null -> Box(Modifier.fillMaxSize())
        true -> WelcomeScreen(lunaViewModel { c, _ -> WelcomeViewModel(c) }) { Welcome.seen(context); cards = false }
        false -> content()
    }
}
