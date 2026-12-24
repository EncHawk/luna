@file:OptIn(ExperimentalMaterial3Api::class)

package app.luna.chess.nav

import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Face
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.dialog
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import app.luna.chess.di.LocalAppContainer
import app.luna.chess.di.lunaViewModel
import app.luna.chess.ui.analyze.AnalyzeScreen
import app.luna.chess.ui.analyze.AnalyzeViewModel
import app.luna.chess.ui.games.GamesScreen
import app.luna.chess.ui.games.GamesViewModel
import app.luna.chess.ui.games.ImportDialogContent
import app.luna.chess.ui.games.ImportViewModel
import app.luna.chess.ui.learn.LearnScreen
import app.luna.chess.ui.learn.LearnViewModel
import app.luna.chess.ui.play.PlayScreen
import app.luna.chess.ui.play.PlayViewModel
import app.luna.chess.ui.review.ReviewScreen
import app.luna.chess.ui.review.ReviewViewModel
import app.luna.chess.ui.settings.HelpScreen
import app.luna.chess.ui.settings.ModelsViewModel
import app.luna.chess.ui.settings.NarratorModelsScreen
import app.luna.chess.ui.settings.SettingsScreen
import app.luna.chess.ui.settings.SettingsViewModel
import app.luna.chess.ui.status.StatusChip
import app.luna.chess.ui.status.StatusSheet
import app.luna.chess.ui.train.TrainScreen
import app.luna.chess.ui.train.TrainViewModel

fun Tab.icon(): ImageVector = when (this) {
    Tab.ANALYZE -> Icons.Filled.Search
    Tab.GAMES -> Icons.AutoMirrored.Filled.List
    Tab.LEARN -> Icons.Filled.Face
    Tab.TRAIN -> Icons.Filled.Refresh
    Tab.PLAY -> Icons.Filled.PlayArrow
}

/** Builds the navigator over a NavController with the tab/push semantics described in [NavMode]. */
fun navigatorFor(nav: NavHostController) = LunaNavigator(
    go = { route, mode ->
        when (mode) {
            NavMode.PUSH -> nav.navigate(route) { launchSingleTop = true }
            NavMode.TAB, NavMode.TAB_WITH_ARGS -> nav.navigate(route) {
                popUpTo(nav.graph.findStartDestination().id) { saveState = mode == NavMode.TAB }
                launchSingleTop = true
                restoreState = mode == NavMode.TAB
            }
        }
    },
    back = { nav.popBackStack() },
)

/** App shell: slim top bar (title, status chip, settings gear) + bottom tabs + NavHost. */
@Composable
fun LunaApp() {
    val nav = rememberNavController()
    val navigator = remember(nav) { navigatorFor(nav) }
    val entry by nav.currentBackStackEntryAsState()
    val current = NavSpec.forRoute(entry?.destination?.route) ?: NavSpec.of(NavSpec.START)
    // A dialog destination keeps the screen underneath (Games) in charge of the bars.
    val screen = if (current.kind == DestKind.DIALOG) NavSpec.of(DestId.GAMES) else current
    val container = LocalAppContainer.current
    val engine by container.engine.status.collectAsStateWithLifecycle()
    val narrator by container.narrator.status.collectAsStateWithLifecycle()
    var statusOpen by remember { mutableStateOf(false) }
    // PGN shared from another app: open the Import dialog, which takes it from the inbox.
    val shared by container.inbox.pgn.collectAsStateWithLifecycle()
    LaunchedEffect(shared) { if (shared != null && current.id != DestId.IMPORT) navigator.importGame() }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(screen.title) },
                expandedHeight = 52.dp,
                navigationIcon = {
                    if (screen.showBack) IconButton(onClick = navigator::up) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                },
                actions = {
                    screen.actions.forEach { action ->
                        when (action) {
                            TopAction.STATUS -> StatusChip(engine, narrator) { statusOpen = true }
                            TopAction.IMPORT -> IconButton(onClick = { navigator.perform(action) }) { Icon(Icons.Filled.Add, "Import game") }
                            TopAction.SETTINGS -> IconButton(onClick = { navigator.perform(action) }) { Icon(Icons.Filled.Settings, "Settings") }
                        }
                    }
                },
            )
        },
        bottomBar = {
            if (screen.showBottomBar) NavigationBar {
                Tab.entries.forEach { tab ->
                    NavigationBarItem(
                        selected = screen.tab == tab,
                        onClick = { navigator.tab(tab) },
                        icon = { Icon(tab.icon(), null) },
                        label = { Text(tab.label) },
                    )
                }
            }
        },
    ) { padding ->
        NavHost(nav, startDestination = NavSpec.of(NavSpec.START).route, modifier = Modifier.padding(padding)) {
            for (d in NavSpec.destinations) {
                val args = d.args.map { name -> navArgument(name) { type = NavType.StringType; nullable = name != "reviewId"; if (name != "reviewId") defaultValue = null } }
                if (d.kind == DestKind.DIALOG) {
                    dialog(d.route, args, dialogProperties = DialogProperties(usePlatformDefaultWidth = false)) { DestinationScreen(d.id, navigator) }
                } else {
                    composable(d.route, args) { DestinationScreen(d.id, navigator) }
                }
            }
        }
    }

    if (statusOpen) {
        StatusSheet(engine, narrator, onModels = { statusOpen = false; navigator.narratorModels() }, onHelp = { statusOpen = false; navigator.help() }, onDismiss = { statusOpen = false })
    }
}

/** One screen per destination. The `when` is exhaustive, so every [DestId] must have a screen. */
@Composable
private fun DestinationScreen(id: DestId, nav: LunaNavigator) {
    when (id) {
        DestId.ANALYZE -> AnalyzeScreen(lunaViewModel { c, h -> AnalyzeViewModel(c, h) }, nav)
        DestId.GAMES -> GamesScreen(lunaViewModel { c, _ -> GamesViewModel(c) }, nav)
        DestId.IMPORT -> androidx.compose.foundation.layout.Box(Modifier.padding(16.dp)) { ImportDialogContent(lunaViewModel { c, _ -> ImportViewModel(c) }, nav) }
        DestId.REVIEW -> ReviewScreen(lunaViewModel { c, h -> ReviewViewModel(c, h) }, nav)
        DestId.LEARN -> LearnScreen(lunaViewModel { c, h -> LearnViewModel(c, h) }, nav)
        DestId.TRAIN -> TrainScreen(lunaViewModel { c, _ -> TrainViewModel(c) }, nav)
        DestId.PLAY -> PlayScreen(lunaViewModel { c, _ -> PlayViewModel(c) }, nav)
        DestId.SETTINGS -> SettingsScreen(lunaViewModel { c, _ -> SettingsViewModel(c) }, nav)
        DestId.SETTINGS_MODELS -> NarratorModelsScreen(lunaViewModel { c, _ -> ModelsViewModel(c) })
        DestId.SETTINGS_HELP -> HelpScreen()
    }
}
