package app.luna.chess.di

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.luna.chess.core.ChessGame
import app.luna.chess.core.DailyPuzzles
import app.luna.chess.core.DeckRepository
import app.luna.chess.core.EngineAnalysis
import app.luna.chess.core.Feature
import app.luna.chess.core.FeatureGate
import app.luna.chess.core.ModelStore
import app.luna.chess.core.Luna
import app.luna.chess.core.OpeningPrep
import app.luna.chess.core.PhoneV1Features
import app.luna.chess.core.ReviewInfo
import app.luna.chess.core.ReviewOptions
import app.luna.chess.core.ReviewRepository
import app.luna.chess.core.ReviewStatus
import app.luna.chess.core.Settings
import app.luna.chess.core.model.Side
import app.luna.chess.core.SettingsStore
import app.luna.chess.core.PlayHelp
import app.luna.chess.core.SocraticCoach
import app.luna.chess.core.fake.FakeLuna
import app.luna.chess.integration.CoachChessGame
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Service locator for the domain interfaces: [app.luna.chess.services.LocalContainer] in the app, [FakeAppContainer] in previews and tests. */
/** One answer of Luna's that the player reports, with what led to it. Nothing about the player goes with it. */
data class LunaReport(val reason: String, val answer: String, val question: String?, val fen: String?)

/** Returns when the report has arrived; throws an IOException with a message for the player otherwise. */
fun interface LunaReports { suspend fun send(report: LunaReport) }

/** What the loading screen waits for, in order. [READY] also covers a phone on which Stockfish cannot run. */
enum class Startup { SETTINGS, ENGINE, READY }

interface AppContainer {
    val chess: ChessGame
    /** Stockfish on this phone: play, training and openings. */
    val engine: EngineAnalysis
    /** The Stockfish behind the Analyze tab and game reviews. */
    val gameEngine: EngineAnalysis get() = engine
    /** [gameEngine], reviews and Luna run in the cloud, so the phone needs no model. */
    val cloud: Boolean get() = false
    /** There is internet. Luna in the cloud needs it. */
    val online: StateFlow<Boolean> get() = MutableStateFlow(true)
    /** False while the Stockfish on this phone does the cloud's work, because the cloud cannot be reached. */
    val cloudOpen: StateFlow<Boolean> get() = online
    val luna: Luna
    val models: ModelStore
    val reviews: ReviewRepository
    val deck: DeckRepository
    val settings: SettingsStore
    val socratic: SocraticCoach
    /** Hints and moves during a game in Play. */
    val help: PlayHelp
    val openings: OpeningPrep
    val daily: DailyPuzzles
    /** Where a bad answer of Luna's is reported; null in a build without the cloud. */
    val reports: LunaReports? get() = null

    /** Feature gating (SPEC-ANDROID 2.1): only navigation and ViewModel entry points ask it. */
    val features: FeatureGate

    /** PGN text received through the share sheet, waiting for the Import dialog. */
    val inbox: SharedInbox

    /** Sample services have nothing to load. */
    val startup: StateFlow<Startup> get() = MutableStateFlow(Startup.READY)
}

fun AppContainer.enabled(feature: Feature) = features.isEnabled(feature)

/** One line at a low depth: what the phone's own Stockfish manages quickly and without getting warm. */
fun quickReview(side: Side? = null) = ReviewOptions(depth = Settings.REVIEW_DEPTH_RANGE.first, multiPv = 1, side = side)

/** The depth and lines from Settings. */
fun AppContainer.fullReview(side: Side? = null) = settings.settings.value.let { ReviewOptions(depth = it.reviewDepth, multiPv = it.multiPv, side = side) }

fun ReviewInfo.covers(o: ReviewOptions) = depth >= (o.depth ?: 0) && multiPv >= (o.multiPv ?: 0)

/** The Stockfish on this phone does the reviews and analysis now, although this build has a cloud for them. */
val AppContainer.onPhoneOnly: Boolean get() = cloud && !cloudOpen.value

/**
 * The review to show for a game. A finished full review is best. Otherwise a finished quick one can be read at once
 * while the full one runs behind it, and so can the moves of one that is still being made (the daily sync reviews new
 * games by itself): it goes on from there instead of from the first move. With nothing to read it starts the full review, or without internet (or when
 * Settings ask for it) the quick one; the full one is then the player's choice on the review screen.
 */
suspend fun AppContainer.openReview(gameId: String, side: Side? = null): String {
    val full = fullReview(side)
    val quick = settings.settings.value.quickReview || onPhoneOnly
    val known = reviews.reviewsOf(gameId)
    val finished = known.filter { it.status == ReviewStatus.DONE }
    finished.firstOrNull { it.covers(full) }?.let { return it.id }
    val readable = finished.firstOrNull { it.covers(quickReview()) }
        // A half-made full review is no quick read on this phone.
        ?: known.filter { it.unfinished && it.done > 0 && it.covers(quickReview()) && !(quick && it.covers(full)) }.maxByOrNull { it.done }
    if (readable == null) return reviews.startReview(gameId, if (quick) quickReview(side) else full)
    if (!quick && !readable.covers(full)) reviews.startReview(gameId, full)
    return readable.id
}

/** One pending shared PGN at a time; the Import dialog takes it. */
class SharedInbox {
    private val _pgn = MutableStateFlow<String?>(null)
    val pgn: StateFlow<String?> = _pgn.asStateFlow()
    fun put(text: String) { _pgn.value = text }
    fun take(): String? = _pgn.value.also { _pgn.value = null }

    /** The reminder of new puzzles was tapped and they are not on the screen yet. */
    private val _puzzles = MutableStateFlow(false)
    val puzzles: StateFlow<Boolean> = _puzzles.asStateFlow()
    fun askForPuzzles() { _puzzles.value = true }
    fun puzzlesOpened() { _puzzles.value = false }
}

/** Which rules core backs a [FakeAppContainer]. */
enum class ChessBinding { COACH, FAKE }

/** Which engine backs a [FakeAppContainer]. */
enum class EngineBinding { STOCKFISH, FAKE }

/**
 * Fakes for every service, except [chess] when [chessBinding] is [ChessBinding.COACH] and [engine] when
 * [engineBinding] is [EngineBinding.STOCKFISH] (built once, on first use, by [stockfish]; without a factory
 * the fake is used). The phone feature set (no Maia) is the default.
 */
class FakeAppContainer(
    private val fakes: FakeLuna = FakeLuna(),
    override val features: FeatureGate = PhoneV1Features,
    val chessBinding: ChessBinding = ChessBinding.FAKE,
    val engineBinding: EngineBinding = EngineBinding.FAKE,
    private val stockfish: (() -> EngineAnalysis)? = null,
) : AppContainer {
    override val inbox = SharedInbox()
    override val chess: ChessGame = when (chessBinding) {
        ChessBinding.COACH -> CoachChessGame()
        ChessBinding.FAKE -> fakes.chess
    }
    override val engine: EngineAnalysis by lazy {
        stockfish?.takeIf { engineBinding == EngineBinding.STOCKFISH }?.invoke() ?: fakes.engine
    }
    override val luna: Luna get() = fakes.luna
    override val models: ModelStore get() = fakes.models
    override val reviews: ReviewRepository get() = fakes.reviews
    override val deck: DeckRepository get() = fakes.deck
    override val settings: SettingsStore get() = fakes.settings
    override val socratic: SocraticCoach get() = fakes.socratic
    override val help: PlayHelp get() = fakes.help
    override val openings: OpeningPrep get() = fakes.openings
    override val daily: DailyPuzzles get() = fakes.daily
}

val LocalAppContainer = staticCompositionLocalOf<AppContainer> { error("AppContainer not provided") }

/** ViewModel scoped to the current back-stack entry, built from the app container and its saved args. */
@Composable
inline fun <reified VM : ViewModel> lunaViewModel(crossinline create: (AppContainer, SavedStateHandle) -> VM): VM {
    val container = LocalAppContainer.current
    return viewModel(factory = viewModelFactory { initializer { create(container, createSavedStateHandle()) } })
}
