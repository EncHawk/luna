package app.luna.chess.nav

import app.luna.chess.core.tree.GameAt
import java.net.URLEncoder

/** Every destination in the app. The NavHost registers exactly these (an exhaustive `when` over [DestId]). */
enum class DestId { ANALYZE, GAMES, IMPORT, REVIEW, OPENINGS, DAILY, TRAIN, LEARN, PLAY, SETTINGS, SETTINGS_MODELS, SETTINGS_HELP, SETTINGS_ABOUT }

enum class DestKind { SCREEN, DIALOG }

/** Bottom-bar tabs, in display order. */
enum class Tab(val dest: DestId, val label: String) {
    ANALYZE(DestId.ANALYZE, "Analyze"),
    GAMES(DestId.GAMES, "Games"),
    OPENINGS(DestId.OPENINGS, "Openings"),
    /** Daily puzzles and the blunder deck, switched at the top of each. Guess-the-move rounds open here from a game, a position or a card. */
    TRAIN(DestId.DAILY, "Train"),
    PLAY(DestId.PLAY, "Play"),
}

/** Top app bar actions. The status chip opens a sheet that links to the Luna model screen. */
enum class TopAction { STATUS, IMPORT, SETTINGS }

data class Destination(
    val id: DestId,
    /** Route pattern as registered with Navigation Compose. */
    val route: String,
    val title: String,
    /** Which tab is highlighted while this destination is shown (null hides the bottom bar). */
    val tab: Tab?,
    val kind: DestKind = DestKind.SCREEN,
    val showBack: Boolean = false,
    val actions: List<TopAction>,
    /** Nullable string arguments in the route pattern. */
    val args: List<String> = emptyList(),
    /** In-screen links (buttons, menu items, list taps) to other destinations. */
    val links: List<DestId> = emptyList(),
) {
    val baseRoute: String get() = route.substringBefore('?').substringBefore("/{")
    val showBottomBar: Boolean get() = tab != null && kind == DestKind.SCREEN
}

object Routes {
    const val ANALYZE = "analyze?fen={fen}&pgn={pgn}&at={at}&bottom={bottom}"
    const val GAMES = "games"
    const val IMPORT = "games/import"
    const val REVIEW = "review/{reviewId}"
    const val LEARN = "learn?fen={fen}&reviewId={reviewId}&ply={ply}&cardId={cardId}"
    const val TRAIN = "train"
    const val DAILY = "daily"
    const val OPENINGS = "openings?chapterId={chapterId}"
    const val PLAY = "play"
    const val SETTINGS = "settings"
    const val SETTINGS_MODELS = "settings/models"
    const val SETTINGS_HELP = "settings/help"
    const val SETTINGS_ABOUT = "settings/about"

    /** Encodes an argument for a route; spaces become %20 because Navigation decodes with Uri.decode. */
    fun encode(value: String): String = URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    /** [game] brings the moves around [fen]; without it, or when it cannot be read, Analyze starts from [fen] alone. */
    fun analyze(fen: String? = null, game: GameAt? = null): String =
        if (fen == null) "analyze" else "analyze?fen=${encode(fen)}" + game?.let { "&pgn=${encode(it.pgn)}&at=${encode(it.at)}&bottom=${it.bottom.name}" }.orEmpty()
    fun openings(chapterId: String? = null): String = if (chapterId == null) "openings" else "openings?chapterId=${encode(chapterId)}"
    fun review(reviewId: String): String = "review/${encode(reviewId)}"
    fun learn(fen: String? = null, reviewId: String? = null, ply: Int? = null, cardId: String? = null): String {
        val query = listOfNotNull(
            fen?.let { "fen=${encode(it)}" },
            reviewId?.let { "reviewId=${encode(it)}" },
            ply?.let { "ply=$it" },
            cardId?.let { "cardId=${encode(it)}" },
        )
        return if (query.isEmpty()) "learn" else "learn?" + query.joinToString("&")
    }
}

object NavSpec {
    val START = DestId.ANALYZE

    private val tabActions = listOf(TopAction.STATUS, TopAction.SETTINGS)

    val destinations: List<Destination> = listOf(
        Destination(DestId.ANALYZE, Routes.ANALYZE, "Analyze", Tab.ANALYZE, actions = tabActions, args = listOf("fen", "pgn", "at", "bottom"),
            links = listOf(DestId.LEARN, DestId.IMPORT)),
        Destination(DestId.GAMES, Routes.GAMES, "Games", Tab.GAMES, actions = listOf(TopAction.STATUS, TopAction.IMPORT, TopAction.SETTINGS),
            links = listOf(DestId.REVIEW, DestId.IMPORT)),
        Destination(DestId.IMPORT, Routes.IMPORT, "Import a game", Tab.GAMES, kind = DestKind.DIALOG, actions = emptyList(),
            links = listOf(DestId.REVIEW)),
        Destination(DestId.REVIEW, Routes.REVIEW, "Game review", Tab.GAMES, showBack = true, actions = tabActions, args = listOf("reviewId"),
            links = listOf(DestId.LEARN, DestId.TRAIN, DestId.ANALYZE, DestId.PLAY)),
        Destination(DestId.LEARN, Routes.LEARN, "Guess the move", Tab.TRAIN, actions = tabActions, args = listOf("fen", "reviewId", "ply", "cardId"),
            links = listOf(DestId.DAILY, DestId.TRAIN)),
        Destination(DestId.OPENINGS, Routes.OPENINGS, "Openings", Tab.OPENINGS, actions = tabActions, args = listOf("chapterId"), links = listOf(DestId.ANALYZE)),
        Destination(DestId.DAILY, Routes.DAILY, "Daily puzzles", Tab.TRAIN, actions = tabActions, links = listOf(DestId.TRAIN, DestId.REVIEW)),
        Destination(DestId.TRAIN, Routes.TRAIN, "Blunder deck", Tab.TRAIN, actions = tabActions, links = listOf(DestId.DAILY, DestId.LEARN)),
        Destination(DestId.PLAY, Routes.PLAY, "Play", Tab.PLAY, actions = tabActions, links = listOf(DestId.ANALYZE)),
        Destination(DestId.SETTINGS, Routes.SETTINGS, "Settings", null, showBack = true, actions = emptyList(),
            links = listOf(DestId.SETTINGS_MODELS, DestId.SETTINGS_HELP, DestId.SETTINGS_ABOUT)),
        Destination(DestId.SETTINGS_MODELS, Routes.SETTINGS_MODELS, "Luna model", null, showBack = true, actions = emptyList()),
        Destination(DestId.SETTINGS_HELP, Routes.SETTINGS_HELP, "Help & gestures", null, showBack = true, actions = emptyList()),
        Destination(DestId.SETTINGS_ABOUT, Routes.SETTINGS_ABOUT, "About & licences", null, showBack = true, actions = emptyList()),
    )

    fun of(id: DestId): Destination = destinations.first { it.id == id }

    /** Destination for a back-stack route pattern (NavDestination.route). */
    fun forRoute(route: String?): Destination? = destinations.firstOrNull { it.route == route }

    /** Where a top-bar action leads. STATUS opens a sheet whose link goes to the Luna model screen. */
    fun actionTarget(action: TopAction): DestId = when (action) {
        TopAction.STATUS -> DestId.SETTINGS_MODELS
        TopAction.IMPORT -> DestId.IMPORT
        TopAction.SETTINGS -> DestId.SETTINGS
    }

    /** Every destination one tap away: links, top-bar actions and (when shown) the bottom bar. */
    fun outgoing(id: DestId): Set<DestId> {
        val d = of(id)
        val tabs = if (d.showBottomBar) Tab.entries.map { it.dest } else emptyList()
        return (d.links + d.actions.map(::actionTarget) + tabs).toSet()
    }

    fun reachableFrom(start: DestId = START): Set<DestId> {
        val seen = linkedSetOf(start)
        val queue = ArrayDeque(listOf(start))
        while (queue.isNotEmpty()) for (next in outgoing(queue.removeFirst())) if (seen.add(next)) queue.addLast(next)
        return seen
    }

    /** True when [route] (a concrete route) matches [pattern] (a registered pattern with {args}). */
    fun matches(pattern: String, route: String): Boolean {
        // Compared part by part, not with a regex: Android's regex engine refuses some that the JVM running the tests takes.
        val wanted = pattern.substringBefore('?').split('/')
        val parts = route.substringBefore('?').split('/')
        if (wanted.size != parts.size) return false
        if (!wanted.zip(parts).all { (want, part) -> if (want.startsWith('{') && want.endsWith('}')) part.isNotEmpty() else want == part }) return false
        val allowed = pattern.substringAfter('?', "").split('&').filter { it.isNotEmpty() }.map { it.substringBefore('=') }.toSet()
        val given = route.substringAfter('?', "").split('&').filter { it.isNotEmpty() }.map { it.substringBefore('=') }
        return given.all { it in allowed }
    }

    fun resolve(route: String): Destination? = destinations.firstOrNull { matches(it.route, route) }
}
