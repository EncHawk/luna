package app.luna.chess.ui.openings

import android.app.Activity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.tooling.preview.Preview
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.luna.chess.di.FakeAppContainer
import app.luna.chess.nav.LunaNavigator
import app.luna.chess.ui.theme.LunaTheme

@Composable
fun OpeningsScreen(vm: OpeningsViewModel, nav: LunaNavigator) {
    val s by vm.state.collectAsStateWithLifecycle()
    val chapter = s.chapter
    BackHandler(enabled = chapter != null) { vm.closeChapter() }
    // Another tab or app: a long search must not keep the phone warm. Turning the phone is not leaving.
    val activity = LocalContext.current as? Activity
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { if (activity?.isChangingConfigurations != true) vm.stopExploring() }

    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(s.message) { s.message?.let { snackbar.showSnackbar(it); vm.messageShown() } }
    Box(Modifier.fillMaxSize()) {
        if (chapter == null) OpeningsHome(s, vm, nav) else key(chapter.chapter.id) { ChapterScreen(s, chapter, vm, nav) }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
    }
}

@Preview(showBackground = true, widthDp = 400, heightDp = 800)
@Composable
private fun OpeningsScreenPreview() {
    val vm = remember { OpeningsViewModel(FakeAppContainer(), SavedStateHandle()) }
    LunaTheme { OpeningsHome(OpeningsState(), vm, LunaNavigator({ _, _ -> }, {})) }
}
