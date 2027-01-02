@file:OptIn(ExperimentalMaterial3Api::class)

package app.luna.chess.nav

import androidx.compose.foundation.layout.padding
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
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
import app.luna.chess.ui.common.LunaIcons
import app.luna.chess.ui.common.OneLine
import app.luna.chess.ui.daily.DailyScreen
import app.luna.chess.ui.daily.DailyViewModel
import app.luna.chess.ui.games.GamesScreen
import app.luna.chess.ui.games.GamesViewModel
import app.luna.chess.ui.games.ImportDialogContent
import app.luna.chess.ui.games.ImportViewModel
import app.luna.chess.ui.learn.LearnScreen
import app.luna.chess.ui.learn.LearnViewModel
import app.luna.chess.ui.openings.OpeningsScreen
import app.luna.chess.ui.openings.OpeningsViewModel
import app.luna.chess.ui.play.PlayScreen
import app.luna.chess.ui.play.PlayViewModel
import app.luna.chess.ui.review.ReviewScreen
import app.luna.chess.ui.review.ReviewViewModel
import app.luna.chess.ui.settings.AboutScreen
import app.luna.chess.ui.settings.HelpScreen
import app.luna.chess.ui.settings.LunaModelScreen
import app.luna.chess.ui.settings.LunaModelViewModel
import app.luna.chess.ui.settings.SettingsScreen
import app.luna.chess.ui.settings.SettingsViewModel
import app.luna.chess.ui.status.StatusChip
import app.luna.chess.ui.status.StatusSheet
import app.luna.chess.ui.train.TrainScreen
import app.luna.chess.ui.train.TrainViewModel
import kotlinx.coroutines.launch

fun Tab.icon(): ImageVector = when (this) {
    Tab.ANALYZE -> LunaIcons.Analyze
    Tab.GAMES -> LunaIcons.Graph
    Tab.OPENINGS -> LunaIcons.Book
    Tab.TRAIN -> LunaIcons.Deck
    Tab.PLAY -> LunaIcons.Position
}

/** Builds the navigator over a NavController with the tab/push semantics described in [NavMode]. */
fun navigatorFor(nav: NavHostController) = LunaNavigator(
    go = { route, mode ->
        when (mode) {
            NavMode.PUSH -> nav.navigate(route) { launchSingleTop = true }
            NavMode.TAB, NavMode.TAB_WITH_ARGS -> if (mode == NavMode.TAB_WITH_ARGS || !nav.backTo(route)) nav.navigate(route) {
                popUpTo(nav.graph.findStartDestination().id) {
                    saveState = mode == NavMode.TAB
                    // The start screen stays at the bottom of the stack and would be reused, with what it was opened with before.
                    inclusive = mode == NavMode.TAB_WITH_ARGS && NavSpec.resolve(route)?.id == NavSpec.START
                }
                launchSingleTop = true
                restoreState = mode == NavMode.TAB
            }
        }
    },
    back = { nav.popBackStack() },
)

/**
 * Goes back to a tab's own screen when it is under the one on top, as Play is under the review of the game just played.
 * Restoring the tab would bring that review back with it. Not for the start screen, which is under every tab.
 */
private fun NavHostController.backTo(route: String): Boolean {
    val tab = NavSpec.resolve(route)?.takeIf { it.id != NavSpec.START } ?: return false
    return popBackStack(tab.route, inclusive = false)
}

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
    val engine by container.gameEngine.status.collectAsStateWithLifecycle()
    val luna by container.luna.status.collectAsStateWithLifecycle()
    val model by container.models.model.collectAsStateWithLifecycle()
    var statusOpen by remember { mutableStateOf(false) }
    // PGN shared from another app: open the Import dialog, which takes it from the inbox.
    val shared by container.inbox.pgn.collectAsStateWithLifecycle()
    LaunchedEffect(shared) { if (shared != null && current.id != DestId.IMPORT) navigator.importGame() }
    val puzzles by container.inbox.puzzles.collectAsStateWithLifecycle()
    LaunchedEffect(puzzles) { if (puzzles) { navigator.puzzles(); container.inbox.puzzlesOpened() } }

    // Every time the app comes to the front: fetch the followed accounts' new games if today's have not been.
    val scope = rememberCoroutineScope()
    LifecycleEventEffect(Lifecycle.Event.ON_START) { scope.launch { container.daily.syncIfDue() } }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(screen.title) },
                expandedHeight = 52.dp,
                navigationIcon = {
                    if (screen.showBack) IconButton(onClick = navigator::up) { Icon(LunaIcons.Prev, "Back") }
                },
                actions = {
                    screen.actions.forEach { action ->
                        when (action) {
                            TopAction.STATUS -> StatusChip(engine, luna, model.takeUnless { container.cloud }) { statusOpen = true }
                            TopAction.IMPORT -> IconButton(onClick = { navigator.perform(action) }) { Icon(LunaIcons.Import, "Import game") }
                            TopAction.SETTINGS -> IconButton(onClick = { navigator.perform(action) }) { Icon(LunaIcons.Settings, "Settings") }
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
                        label = { OneLine { Text(tab.label) } },
                    )
                }
            }
        },
    ) { padding ->
        NavHost(nav, startDestination = NavSpec.of(NavSpec.START).route, modifier = Modifier.padding(padding)) {
            for (d in NavSpec.destinations) {
                val args = d.args.map { name -> val inPath = "/{$name}" in d.route; navArgument(name) { type = NavType.StringType; nullable = !inPath; if (!inPath) defaultValue = null } }
                if (d.kind == DestKind.DIALOG) {
                    dialog(d.route, args, dialogProperties = DialogProperties(usePlatformDefaultWidth = false)) { DestinationScreen(d.id, navigator) }
                } else {
                    composable(d.route, args) { DestinationScreen(d.id, navigator) }
                }
            }
        }
    }

    if (statusOpen) {
        StatusSheet(engine, luna, model.takeUnless { container.cloud }, onModel = { statusOpen = false; navigator.lunaModel() }, onHelp = { statusOpen = false; navigator.help() }, onDismiss = { statusOpen = false })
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
        DestId.OPENINGS -> OpeningsScreen(lunaViewModel { c, h -> OpeningsViewModel(c, h) }, nav)
        DestId.DAILY -> DailyScreen(lunaViewModel { c, _ -> DailyViewModel(c) }, nav)
        DestId.TRAIN -> TrainScreen(lunaViewModel { c, _ -> TrainViewModel(c) }, nav)
        DestId.PLAY -> PlayScreen(lunaViewModel { c, _ -> PlayViewModel(c) }, nav)
        DestId.SETTINGS -> SettingsScreen(lunaViewModel { c, _ -> SettingsViewModel(c) }, nav)
        DestId.SETTINGS_MODELS -> LunaModelScreen(lunaViewModel { c, _ -> LunaModelViewModel(c) })
        DestId.SETTINGS_HELP -> HelpScreen()
        DestId.SETTINGS_ABOUT -> AboutScreen()
    }
}
