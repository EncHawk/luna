package app.luna.chess.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import app.luna.chess.BuildConfig
import app.luna.chess.Store
import app.luna.chess.ui.common.Muted
import app.luna.chess.ui.common.ScrollPage
import app.luna.chess.ui.common.SectionTitle

/** A work inside the app, where its source is, and its licence: a file in assets/licenses. */
internal enum class Inside(val title: String, val about: String, val source: String, val file: String) {
    STOCKFISH("Stockfish", "The chess engine, unmodified, with its network. GPL version 3.", "https://github.com/official-stockfish/Stockfish/tree/feb944e2d7a5549e46a7fa741422e2729b4be706", "GPL-3.0.txt"),
    MAIA("Maia Chess", "The networks that play like people, by the CSSLab in Toronto. GPL version 3.", "https://github.com/CSSLab/maia-chess", "GPL-3.0.txt"),
    LLAMA("llama.cpp", "Runs Luna on the phone. MIT licence.", "https://github.com/ggml-org/llama.cpp", "llama.cpp-MIT.txt"),
    GEMMA("Gemma 4 E4B", "Luna is Google's Gemma 4, trained further on chess explanations. Apache License 2.0.", "https://huggingface.co/D-Leap07/Luna", "Apache-2.0.txt"),
    ANDROIDX("AndroidX, Jetpack Compose and Kotlin", "What the app is built with. Apache License 2.0.", "https://github.com/androidx/androidx", "Apache-2.0.txt"),
    OPENINGS("Lichess opening names", "chess-openings, given to the public domain (CC0).", "https://github.com/lichess-org/chess-openings", "CC0-1.0.txt"),
}

@Composable
fun AboutScreen() {
    val browser = LocalUriHandler.current
    val assets = LocalContext.current.assets
    var open by remember { mutableStateOf<Inside?>(null) }
    ScrollPage {
        Text("Knightly ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.titleLarge)
        Muted("Knightly is not connected with Lichess or Chess.com. It reads only their public games.")
        TextButton(onClick = { browser.openUri(Store.PRIVACY) }) { Text("Privacy policy") }
        TextButton(onClick = { browser.openUri(Store.ISSUES) }) { Text("Report a problem") }
        HorizontalDivider()
        SectionTitle("Free software")
        Text("Knightly is free software under the GNU General Public License, version 3. You may use, study, share and change it. It comes without any warranty.")
        TextButton(onClick = { browser.openUri(Store.SOURCE) }) { Text("Source code of this version") }
        SectionTitle("What is inside")
        Inside.entries.forEach { w ->
            Column(Modifier.fillMaxWidth().clickable { open = w.takeIf { open != it } }.padding(vertical = 6.dp)) {
                Text(w.title, style = MaterialTheme.typography.titleSmall)
                Muted(w.about)
                if (open == w) {
                    TextButton(onClick = { browser.openUri(w.source) }) { Text("Source") }
                    val text = remember(w) { assets.open("licenses/${w.file}").bufferedReader().use { it.readText() } }
                    SelectionContainer { Text(text, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall) }
                }
            }
        }
    }
}
