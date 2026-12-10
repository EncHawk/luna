package app.luna.chess.core.fake

import app.luna.chess.core.ModelStore
import app.luna.chess.core.Settings
import app.luna.chess.core.SettingsStore
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

class FakeSettingsStore(initial: Settings = Settings()) : SettingsStore {
    private val _settings = MutableStateFlow(initial)
    override val settings: StateFlow<Settings> = _settings.asStateFlow()
    override suspend fun update(transform: (Settings) -> Settings) = _settings.update { transform(it).clamped() }
}

/**
 * All fake services wired together. The app builds one of these until the native engine and narrator
 * land; tests pass a test dispatcher and a tiny [stepMillis] so everything runs in virtual time.
 */
class FakeLuna(
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + dispatcher),
    stepMillis: Long = 60,
) {
    val chess = FakeChessGame()
    val settings = FakeSettingsStore()
    private val brain = FakeBrain(chess)
    val engine = FakeEngineAnalysis(brain, chess, dispatcher, stepMillis)
    val narrator = FakeNarrator(brain, chess, settings, scope, dispatcher, stepMillis)
    /** The fake narrator also plays the model store. */
    val models: ModelStore get() = narrator
    val reviews = FakeReviewRepository(chess, brain, scope, dispatcher, stepMillis)
    val deck = FakeDeckRepository(chess, brain, reviews, stepMillis)
    val socratic = FakeSocraticCoach(chess, brain, reviews, deck, stepMillis)
}
