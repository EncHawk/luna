package app.luna.chess

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import app.luna.chess.core.Card
import app.luna.chess.core.DailyPuzzle
import app.luna.chess.core.DailyPuzzles
import app.luna.chess.core.DailySet
import app.luna.chess.core.DailyState
import app.luna.chess.core.FollowedPlayer
import app.luna.chess.core.GameSite
import app.luna.chess.core.Luna
import app.luna.chess.core.LunaCheck
import app.luna.chess.core.LunaEvent
import app.luna.chess.core.LunaMoveLink
import app.luna.chess.core.LunaRequest
import app.luna.chess.core.LunaState
import app.luna.chess.core.LunaStatus
import app.luna.chess.core.PuzzleReason
import app.luna.chess.core.ReviewOptions
import app.luna.chess.core.ReviewStatus
import app.luna.chess.core.ThemeMode
import app.luna.chess.core.model.Side
import app.luna.chess.core.model.Squares
import app.luna.chess.di.AppContainer
import app.luna.chess.di.LocalAppContainer
import app.luna.chess.di.LunaReports
import app.luna.chess.di.Startup
import app.luna.chess.engine.CpuFeatures
import app.luna.chess.llm.LlamaClient
import app.luna.chess.nav.LunaApp
import app.luna.chess.services.EngineSearches
import app.luna.chess.services.LocalLunaCoach
import app.luna.chess.services.cloud.CloudLuna
import app.luna.chess.services.cloud.CloudServer
import app.luna.chess.services.cloud.CloudStockfish
import app.luna.chess.ui.board.cellOf
import app.luna.chess.ui.theme.LunaTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowDialog
import java.io.File
import java.nio.file.Files

/** Not a phone, so it has no /proc/cpuinfo to read. */
@Implements(CpuFeatures::class)
class ThisComputer { @Implementation fun supportsStockfish(cpuinfo: String) = true }

/**
 * Records the demos of the welcome cards (src/main/assets/tour) by using the real app, with this computer's Stockfish in
 * place of the phone's: `./gradlew :app:testDebugUnitTest --tests '*TourRecorder' -Pluna.recordTour`. Run it again
 * after changing how a screen looks. Only Luna's answer is written down here, since the model is too big for this.
 *
 * `-Pluna.storePictures` instead makes large pictures for Google Play in build/store-pictures. There the answer is a
 * real one from the cloud (a few cents), because the store page must show what the app does.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-420dpi", instrumentedPackages = ["app.luna.chess.engine"], shadows = [ThisComputer::class])
class TourRecorder {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()
    private val out = System.getProperty("luna.tour")?.let(::File)
    private val script = StringBuilder()
    private val live = System.getProperty("luna.tourLive") != null
    private val width = if (live) 1080 else WIDTH
    private var clip = ""
    private var frames = 0

    /** What is on the screen now, and where the cursor goes on it. */
    private fun frame(step: Int, at: Offset, tap: Boolean) {
        ui.waitForIdle()
        val root = ui.activity.window.decorView
        val full = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(full); root.draw(canvas)
        ShadowDialog.getLatestDialog()?.takeIf { it.isShowing }?.window?.decorView?.draw(canvas)
        popups().forEach { (view, x, y) -> canvas.save(); canvas.translate(x.toFloat(), y.toFloat()); view.draw(canvas); canvas.restore() }
        val name = "$clip-${frames++}.webp"
        val small = Bitmap.createScaledBitmap(full, width, width * root.height / root.width, true)
        File(out, name).outputStream().use { small.compress(Bitmap.CompressFormat.WEBP_LOSSY, if (live) 100 else 82, it) }
        script.append("$clip $name $step ${"%.4f %.4f".format(java.util.Locale.ROOT, at.x / root.width, at.y / root.height)} ${if (tap) "tap" else "look"}\n")
    }
    /** Open menus: windows of their own, that the activity does not draw. */
    private fun popups(): List<Triple<View, Int, Int>> {
        val global = Class.forName("android.view.WindowManagerGlobal").run { getMethod("getInstance").invoke(null) }
        fun <T> field(name: String): List<T> = global.javaClass.getDeclaredField(name).run { isAccessible = true; @Suppress("UNCHECKED_CAST") (get(global) as List<T>).toList() }
        return field<View>("mViews").zip(field<WindowManager.LayoutParams>("mParams")).filter { (_, p) -> p.type in WindowManager.LayoutParams.FIRST_SUB_WINDOW..WindowManager.LayoutParams.LAST_SUB_WINDOW }.map { (v, p) -> Triple(v, p.x, p.y) }
    }
    private fun tapInMenu(step: Int, node: SemanticsNodeInteraction) { ui.waitForIdle(); val (_, x, y) = popups().last(); frame(step, node.at() + Offset(x.toFloat(), y.toFloat()), tap = true); node.performClick(); ui.waitForIdle() }

    private fun clip(name: String, body: () -> Unit) { clip = name; frames = 0; try { body() } catch (e: Throwable) { clip = "stuck"; frame(0, Offset.Zero, false); throw e } }
    private fun SemanticsNodeInteraction.at(x: Float = 0.5f, y: Float = 0.75f): Offset = fetchSemanticsNode().boundsInWindow.run { Offset(left + width * x, top + height * y) }
    private fun tap(step: Int, node: SemanticsNodeInteraction) { ui.waitForIdle(); frame(step, node.at(), tap = true); node.performClick(); ui.waitForIdle() }
    private fun look(step: Int, node: SemanticsNodeInteraction) = frame(step, node.at(), tap = false)

    private fun has(text: String) = ui.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
    private fun until(text: String) = ui.waitUntil(20_000) { has(text) }
    private fun gone(text: String) = ui.waitUntil(60_000) { !has(text) }
    private fun text(text: String) = ui.onAllNodesWithText(text, substring = true).onFirst()
    private fun icon(name: String) = ui.onAllNodesWithContentDescription(name).onLast()
    private fun tab(name: String) = ui.onAllNodesWithText(name).onLast()
    private fun board() = ui.onNodeWithContentDescription("Chess board", substring = true)
    private fun tapSquare(step: Int, square: String, side: Side) {
        val (c, r) = cellOf(Squares.of(square[0] - 'a', square[1] - '1'), side)
        val x = (c + .5f) / 8; val y = (r + .5f) / 8
        frame(step, board().at(x, y + 0.025f), tap = true)
        board().performTouchInput { click(Offset(x * width, y * height)) }; ui.waitForIdle()
    }

    private fun tapWord(step: Int, node: SemanticsNodeInteraction, word: String) {
        val laid = ArrayList<TextLayoutResult>(); node.fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!(laid)
        val at = laid.single().getBoundingBox(laid.single().layoutInput.text.indexOf(word) + 1).center
        frame(step, node.fetchSemanticsNode().boundsInWindow.topLeft + laid.single().getBoundingBox(laid.single().layoutInput.text.indexOf(word) + 1).bottomCenter, tap = true)
        node.performTouchInput { click(at) }; ui.waitForIdle()
    }

    private object WrittenLuna : Luna {
        override val status = MutableStateFlow(LunaStatus(LunaState.READY))
        override fun talk(request: LunaRequest): Flow<LunaEvent> = flow {
            emit(LunaEvent.Done(ANSWER, listOf("Nf6" to listOf("g8f6"), "Qxf7" to listOf("g8f6", "h5f7"), "g6" to listOf("g7g6")).map { (san, uci) ->
                val at = ANSWER.indexOf(san); LunaMoveLink(at, at + san.length, san, BEFORE, uci, if (uci.size > 1) listOf("Nf6", "Qxf7#") else listOf(san))
            }, LunaCheck(true, emptyList())))
        }
        override suspend fun evidence(fen: String) = error("not used")
        override suspend fun sleep() = Unit
    }

    private fun cloudLuna(): Luna {
        val io = Dispatchers.IO; val token = BuildConfig.CLOUD_TOKEN
        val stockfish = CloudStockfish(CloudServer(BuildConfig.CLOUD_ENGINE_URL, token, io))
        val runtime = CloudLuna(CloudServer(BuildConfig.CLOUD_LUNA_URL, token, io), LlamaClient(BuildConfig.CLOUD_LUNA_URL, token, 15_000), "Luna")
        return LocalLunaCoach(EngineSearches({ stockfish }, io), runtime, runtime.status, {}, io, wakeEarly = true)
    }

    @Test fun record() {
        assumeTrue("only with -Pluna.recordTour", out != null)
        out!!.deleteRecursively(); out.mkdirs()
        val app = RuntimeEnvironment.getApplication() as LunaApplication
        val bin = Files.createTempDirectory("tour")
        Files.createSymbolicLink(bin.resolve("libstockfish.so"), File(System.getProperty("luna.stockfish")!!).toPath())
        app.applicationInfo.nativeLibraryDir = bin.toString()
        val real = app.container
        val now = System.currentTimeMillis()
        val container = object : AppContainer by real {
            override val cloud = true // as in the app people get
            override val luna: Luna = if (live) cloudLuna() else WrittenLuna
            override val reports = LunaReports { }
            override val daily = object : DailyPuzzles by real.daily {
                override val state = MutableStateFlow(DailyState(listOf(FollowedPlayer(GameSite.LICHESS, "You", now)), lastSyncMillis = now, newGames = 1, newPuzzles = 1))
                // The real one makes puzzles only of games it fetched itself.
                private var cards: List<Card>? = null
                override suspend fun today() = DailySet((cards ?: real.deck.dueCards().also { cards = it }).map { DailyPuzzle(it, PuzzleReason.NEW_GAME) })
            }
        }
        runBlocking {
            withTimeout(60_000) { real.startup.first { it == Startup.READY }; println("engine: ${real.engine.status.value}") }
            val game = real.reviews.importPgn(GAME, Side.BLACK).single()
            val id = real.reviews.startReview(game.id, ReviewOptions(depth = 16, multiPv = 3, side = Side.BLACK))
            withTimeout(120_000) { real.reviews.review(id).first { it.status == ReviewStatus.DONE } }
            println("cards: ${real.deck.makeCardsFromReview(id)}")
        }
        ui.setContent { CompositionLocalProvider(LocalAppContainer provides container) { LunaTheme(ThemeMode.LIGHT) { LunaApp() } } }

        clip("analyze") {
            until("Depth 18"); tapSquare(0, "e2", Side.WHITE); tapSquare(0, "e4", Side.WHITE)
            until("Depth 18"); look(1, text("Stockfish"))
            tap(2, icon("Next move")); until("Depth 18"); frame(2, board().at(0.5f, 0.5f), tap = false)
        }
        clip("review") {
            tab("Games").performClick(); until("Opponent"); tap(0, text("Opponent")); until("Reviewed by Stockfish")
            tap(1, text("Critical moments")); until("3… Nf6"); tap(1, text("3… Nf6"))
            tap(2, text("Summary")); look(2, text("Best "))
        }
        clip("luna") {
            tap(0, icon("Ask Luna")); until("Explain this position")
            tap(1, text("Explain Nf6"))
            if (live) { ui.waitUntil(180_000) { has("verified") || has("Try again") }; look(2, text("verified")); ShadowDialog.getLatestDialog()?.dismiss(); return@clip }
            until("g6 first"); tapWord(2, text("g6 first"), "Qxf7"); frame(2, text("g6 first").at(), tap = false)
            ShadowDialog.getLatestDialog()?.dismiss()
        }
        clip("train") {
            icon("Back").performClick(); ui.waitForIdle()
            tap(0, tab("Train")); until("Find the best move")
            tapSquare(1, "g7", Side.BLACK); tapSquare(1, "g6", Side.BLACK); until("Ask Luna why"); look(2, text("Ask Luna why"))
        }
        clip("play") {
            tab("Play").performClick(); until("Start game")
            text("Opponent").performScrollTo(); tap(0, text("Opponent")); until("Maia 1100"); text("Maia 1500").performScrollTo(); tapInMenu(0, text("Maia 1500"))
            text("Start game").performScrollTo(); tap(1, text("Start game")); until("Your move")
            tapSquare(1, "e2", Side.WHITE); tapSquare(1, "e4", Side.WHITE); gone("thinking"); until("Your move"); look(2, text("Hint"))
        }
        clip("openings") {
            tab("Openings").performClick(); until("You play White")
            tap(0, text("Italian")); until("Evans Gambit"); tap(1, text("Evans Gambit")); gone("Evans Gambit\nIn your"); Thread.sleep(2_500); frame(1, board().at(0.5f, 0.6f), tap = false)
            tap(2, text("Weak spots")); Thread.sleep(500); look(2, text("Weak spots"))
        }
        File(out, "tour.txt").writeText(script.toString())
    }

    private companion object {
        const val WIDTH = 720
        /** The scholar's mate, which everybody meets once. */
        const val GAME = "[Event \"Rapid\"]\n[Date \"2026.12.28\"]\n[White \"Opponent\"]\n[Black \"You\"]\n[WhiteElo \"1320\"]\n[BlackElo \"1290\"]\n[Result \"1-0\"]\n\n1. e4 e5 2. Bc4 Nc6 3. Qh5 Nf6 4. Qxf7# 1-0"
        const val BEFORE = "r1bqkbnr/pppp1ppp/2n5/4p2Q/2B1P3/8/PPPP1PPP/RNB1K1NR b KQkq - 3 3"
        const val ANSWER = "The queen and the bishop on c4 both look at f7. Nf6 leaves it alone, so Qxf7 is mate. Play g6 first: it attacks the queen and shuts its way to f7."
    }
}
