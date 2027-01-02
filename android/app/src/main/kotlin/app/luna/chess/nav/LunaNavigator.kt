package app.luna.chess.nav

import app.luna.chess.core.tree.GameAt

/** How a route is opened: as a tab (saved/restored state), as a tab with fresh arguments, or pushed. */
enum class NavMode { TAB, TAB_WITH_ARGS, PUSH }

/**
 * Every navigation the screens can perform. Pure Kotlin so the unit tests can drive it with a recorder;
 * the NavHost passes a [go] that calls NavController with the right options for each [NavMode].
 */
class LunaNavigator(
    private val go: (route: String, mode: NavMode) -> Unit,
    private val back: () -> Unit,
) {
    fun tab(tab: Tab) = go(NavSpec.of(tab.dest).baseRoute, NavMode.TAB)
    fun analyze(fen: String? = null, game: GameAt? = null) = if (fen == null) tab(Tab.ANALYZE) else go(Routes.analyze(fen, game), NavMode.TAB_WITH_ARGS)
    fun games() = tab(Tab.GAMES)
    fun importGame() = go(Routes.IMPORT, NavMode.PUSH)
    fun review(reviewId: String) = go(Routes.review(reviewId), NavMode.PUSH)
    fun learn(fen: String? = null, reviewId: String? = null, ply: Int? = null, cardId: String? = null) =
        if (fen == null && reviewId == null && ply == null && cardId == null) go("learn", NavMode.TAB)
        else go(Routes.learn(fen, reviewId, ply, cardId), NavMode.TAB_WITH_ARGS)
    fun daily() = tab(Tab.TRAIN)
    /** The daily puzzles themselves, whatever was open in the Train tab. */
    fun puzzles() = go(Routes.DAILY, NavMode.TAB_WITH_ARGS)
    fun train() = go(Routes.TRAIN, NavMode.TAB)
    fun openings(chapterId: String? = null) = if (chapterId == null) tab(Tab.OPENINGS) else go(Routes.openings(chapterId), NavMode.TAB_WITH_ARGS)
    fun play() = tab(Tab.PLAY)
    /** Play at the choice of colour and opponent, whatever was on its board. */
    fun newGame() = go(Routes.PLAY, NavMode.TAB_WITH_ARGS)
    fun settings() = go(Routes.SETTINGS, NavMode.PUSH)
    fun lunaModel() = go(Routes.SETTINGS_MODELS, NavMode.PUSH)
    fun help() = go(Routes.SETTINGS_HELP, NavMode.PUSH)
    fun about() = go(Routes.SETTINGS_ABOUT, NavMode.PUSH)
    fun up() = back()

    /** The navigation a top-bar action performs (STATUS only opens its sheet; its link is [lunaModel]). */
    fun perform(action: TopAction) = when (action) {
        TopAction.SETTINGS -> settings()
        TopAction.IMPORT -> importGame()
        TopAction.STATUS -> lunaModel()
    }

    /** Opens any destination with no arguments (used by link tests and deep links). */
    fun open(id: DestId) = when (id) {
        DestId.ANALYZE -> analyze()
        DestId.GAMES -> games()
        DestId.IMPORT -> importGame()
        DestId.REVIEW -> review("r-sample-learner")
        DestId.LEARN -> learn()
        DestId.OPENINGS -> openings()
        DestId.DAILY -> daily()
        DestId.TRAIN -> train()
        DestId.PLAY -> play()
        DestId.SETTINGS -> settings()
        DestId.SETTINGS_MODELS -> lunaModel()
        DestId.SETTINGS_HELP -> help()
        DestId.SETTINGS_ABOUT -> about()
    }
}
