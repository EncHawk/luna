package app.luna.chess

import app.luna.chess.nav.DestId
import app.luna.chess.nav.DestKind
import app.luna.chess.nav.LunaNavigator
import app.luna.chess.nav.NavMode
import app.luna.chess.nav.NavSpec
import app.luna.chess.nav.Routes
import app.luna.chess.nav.Tab
import app.luna.chess.nav.TopAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.URLDecoder

class NavSpecTest {
    private val recorded = mutableListOf<Pair<String, NavMode>>()
    private val navigator = LunaNavigator(go = { r, m -> recorded += r to m }, back = { recorded += "<back>" to NavMode.PUSH })

    @Test fun everyDestinationIsRegisteredOnceWithAUniqueRoute() {
        assertEquals(DestId.entries.toSet(), NavSpec.destinations.map { it.id }.toSet())
        assertEquals(NavSpec.destinations.size, NavSpec.destinations.map { it.route }.toSet().size)
    }

    @Test fun everyRouteIsReachableFromTheStartDestination() {
        assertEquals(DestId.entries.toSet(), NavSpec.reachableFrom(NavSpec.START))
    }

    @Test fun everyDestinationIsReachableFromEveryTab() {
        Tab.entries.forEach { tab -> assertEquals("from ${tab.label}", DestId.entries.toSet(), NavSpec.reachableFrom(tab.dest)) }
    }

    @Test fun bottomBarHasFiveTabsInOrder() {
        assertEquals(listOf("Analyze", "Games", "Openings", "Train", "Play"), Tab.entries.map { it.label })
        Tab.entries.forEach { assertTrue(NavSpec.of(it.dest).showBottomBar) }
    }

    @Test fun settingsGearReachesSettingsFromEveryTab() {
        for (tab in Tab.entries) {
            val dest = NavSpec.of(tab.dest)
            assertTrue("${tab.label} top bar must show the settings gear", TopAction.SETTINGS in dest.actions)
            recorded.clear()
            navigator.perform(TopAction.SETTINGS)
            val (route, mode) = recorded.single()
            assertEquals(DestId.SETTINGS, NavSpec.resolve(route)?.id)
            assertEquals("Settings is pushed, not a tab", NavMode.PUSH, mode)
        }
        assertTrue(TopAction.SETTINGS in NavSpec.of(DestId.REVIEW).actions)
    }

    @Test fun settingsIsAPushedScreenWithSubScreens() {
        val settings = NavSpec.of(DestId.SETTINGS)
        assertEquals(null, settings.tab)
        assertTrue(settings.showBack)
        assertFalse(settings.showBottomBar)
        assertTrue(NavSpec.outgoing(DestId.SETTINGS).containsAll(listOf(DestId.SETTINGS_MODELS, DestId.SETTINGS_HELP)))
        assertFalse(TopAction.SETTINGS in settings.actions)
    }

    @Test fun importIsADialogOnGamesWithATopBarAction() {
        assertEquals(DestKind.DIALOG, NavSpec.of(DestId.IMPORT).kind)
        assertTrue(TopAction.IMPORT in NavSpec.of(DestId.GAMES).actions)
        recorded.clear(); navigator.perform(TopAction.IMPORT)
        assertEquals(DestId.IMPORT, NavSpec.resolve(recorded.single().first)?.id)
    }

    @Test fun statusChipIsOnEveryTabAndLinksToTheLunaModel() {
        Tab.entries.forEach { assertTrue(TopAction.STATUS in NavSpec.of(it.dest).actions) }
        assertEquals(DestId.SETTINGS_MODELS, NavSpec.actionTarget(TopAction.STATUS))
    }

    @Test fun navigatorOpensEveryDestinationWithAResolvableRoute() {
        for (id in DestId.entries) {
            recorded.clear()
            navigator.open(id)
            val route = recorded.single().first
            assertEquals("route $route", id, NavSpec.resolve(route)?.id)
        }
    }

    @Test fun everyDeclaredLinkHasANavigatorRoute() {
        for (d in NavSpec.destinations) for (target in d.links) {
            recorded.clear(); navigator.open(target)
            assertNotNull("${d.id} -> $target", NavSpec.resolve(recorded.single().first))
        }
    }

    @Test fun tabsSaveStateButArgumentLinksStartFresh() {
        recorded.clear()
        navigator.learn()
        navigator.learn(reviewId = "r-1", ply = 6)
        navigator.analyze("8/8/8/4k3/8/8/8/4K3 w - - 0 1")
        navigator.newGame()
        assertEquals(listOf(NavMode.TAB, NavMode.TAB_WITH_ARGS, NavMode.TAB_WITH_ARGS, NavMode.TAB_WITH_ARGS), recorded.map { it.second })
        assertEquals("learn", recorded[0].first)
        assertEquals(DestId.LEARN, NavSpec.resolve(recorded[1].first)?.id)
    }

    @Test fun argumentsAreEncodedSafely() {
        val fen = "r1bqkb1r/pppp1ppp/2n2n2/4p2Q/2B1P3/8/PPPP1PPP/RNB1K1NR w KQkq - 4 4"
        val route = Routes.learn(fen = fen, ply = 3)
        assertFalse(" " in route)
        val value = route.substringAfter("fen=").substringBefore("&")
        assertEquals(fen, URLDecoder.decode(value, "UTF-8"))
        assertEquals("review/r-sample%2Fx", Routes.review("r-sample/x"))
        val game = Routes.analyze(fen, app.luna.chess.core.tree.GameAt("[White \"A & B\"]\n\n1. e4 {100%?} *", "e2e4", app.luna.chess.core.model.Side.BLACK))
        assertEquals(DestId.ANALYZE, NavSpec.resolve(game)?.id)
        assertEquals("[White \"A & B\"]\n\n1. e4 {100%?} *", URLDecoder.decode(game.substringAfter("pgn=").substringBefore("&"), "UTF-8"))
    }

    @Test fun routesMatchPartByPart() {
        assertTrue(NavSpec.matches(Routes.REVIEW, "review/r-1"))
        assertFalse("an empty argument", NavSpec.matches(Routes.REVIEW, "review/"))
        assertFalse("a missing argument", NavSpec.matches(Routes.REVIEW, "review"))
        assertFalse("one part too many", NavSpec.matches(Routes.REVIEW, "review/r-1/more"))
        assertFalse(NavSpec.matches(Routes.GAMES, Routes.IMPORT))
        assertTrue(NavSpec.matches(Routes.LEARN, "learn?ply=3"))
        assertFalse("an argument the screen does not take", NavSpec.matches(Routes.LEARN, "learn?other=3"))
    }

    @Test fun backPopsTheStack() {
        recorded.clear(); navigator.up()
        assertEquals("<back>", recorded.single().first)
    }
}
