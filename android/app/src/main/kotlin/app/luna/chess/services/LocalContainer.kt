package app.luna.chess.services

import android.app.Application
import app.luna.chess.core.EngineAnalysis
import app.luna.chess.core.FeatureGate
import app.luna.chess.core.LunaState
import app.luna.chess.core.LunaStatus
import app.luna.chess.core.ModelState
import app.luna.chess.core.PhoneV1Features
import app.luna.chess.data.LunaData
import app.luna.chess.di.AppContainer
import app.luna.chess.di.SharedInbox
import app.luna.chess.di.Startup
import app.luna.chess.engine.EngineAvailability
import app.luna.chess.engine.android.StockfishExecutable
import app.luna.chess.integration.CoachChessGame
import app.luna.chess.llm.DeviceProbe
import app.luna.chess.llm.LlamaClient
import app.luna.chess.llm.LlamaLuna
import app.luna.chess.llm.LunaGate
import app.luna.chess.llm.LunaModelStore
import app.luna.chess.llm.ServerConfig
import app.luna.chess.services.cloud.CloudConfig
import app.luna.chess.services.cloud.CloudEngineAnalysis
import app.luna.chess.services.cloud.CloudLuna
import app.luna.chess.services.cloud.CloudServer
import app.luna.chess.services.cloud.CloudStockfish
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.File

/**
 * Everything real: Stockfish, SQLite, and Luna through llama-server. Built once by the Application. With [cloud] every
 * review, analysis and answer of Luna comes from there, never from the phone instead; the rest stays on the phone.
 */
class LocalContainer(app: Application, scope: CoroutineScope, override val models: LunaModelStore, cloud: CloudConfig? = null) : AppContainer {
    private val io = Dispatchers.IO
    private val data = LunaData(app)
    private val probe = DeviceProbe(app)

    override val features: FeatureGate = PhoneV1Features
    override val inbox = SharedInbox()
    override val settings = data.lazySettings
    override val chess = CoachChessGame()
    override val engine = StockfishExecutable.service(app, scope, hashMb = { settings.load().engineHashMb }) { StoredEngineCache(data.analysisCache) }

    override val cloud = cloud != null
    private val cloudStockfish = cloud?.let { CloudStockfish(CloudServer(it.engineUrl, it.token, io)) }
    override val gameEngine: EngineAnalysis = cloudStockfish?.let { CloudEngineAnalysis(it, io) } ?: engine

    private val searches = EngineSearches(engine::analyzer, io)
    private val gameSearches = cloudStockfish?.let { EngineSearches({ it }, io) } ?: searches
    private val online = OnlineGames(io)
    override val reviews = LocalReviews({ data.games }, { data.reviews }, gameSearches, online, settings, scope, io)
    override val deck = LocalDeck({ data.cards }, reviews, searches, scope, io)
    override val socratic = LocalSocratic(searches, reviews, deck, settings)
    override val openings = LocalOpenings({ data.prep }, { data.games }, searches, scope, io)
    override val daily = LocalDaily(
        { data.daily }, { data.cards }, reviews, deck, searches, DailyFeed(online), settings, AndroidDailyHost(app), scope, io,
        scanGames = { openings.scanGames() },
    )

    private val cloudLuna = cloud?.let { CloudLuna(CloudServer(it.lunaUrl, it.token, io), LlamaClient(it.lunaUrl, it.token, connectMillis = 15_000), models.model.value.info.name) }

    private val runtime = LlamaLuna(
        scope = scope, modelName = models.model.value.info.name,
        refusal = { LunaGate.refusal(probe.gateInputs(models.isVerified())) },
        config = {
            ServerConfig(probe.executable(), models.file, File(app.cacheDir, "llama").apply { mkdirs() }, probe.threads(), repack = probe.memory().totalMem >= LunaGate.REPACK_TOTAL_MEM)
        },
        idleMillis = { settings.settings.value.narratorIdleMinutes * 60_000L },
    )

    override val luna = if (cloudLuna != null) LocalLunaCoach(gameSearches, cloudLuna, cloudLuna.status, unload = {}, io = io, wakeEarly = true) else LocalLunaCoach(
        searches, runtime,
        combine(runtime.status, models.model) { luna, model ->
            when {
                luna.state == LunaState.READY || luna.state == LunaState.LOADING || model.state == ModelState.READY -> luna
                else -> LunaStatus(LunaState.UNAVAILABLE, when (model.state) {
                    ModelState.CHECKING, ModelState.VERIFYING -> "Checking Luna's model. This takes a moment."
                    ModelState.DOWNLOADING, ModelState.WAITING -> "Luna is still downloading (${(model.fraction * 100).toInt()}%)."
                    else -> "Download Luna's model first (Settings → Luna model)."
                })
            }
        }.stateIn(scope, SharingStarted.Eagerly, LunaStatus()),
        unload = runtime::unload, io = io,
    )

    private val settingsLoaded = MutableStateFlow(false)
    override val startup = combine(settingsLoaded, engine.availability) { loaded, engine ->
        if (!loaded) Startup.SETTINGS else if (engine == EngineAvailability.Starting) Startup.ENGINE else Startup.READY
    }.stateIn(scope, SharingStarted.Eagerly, Startup.SETTINGS)

    init {
        scope.launch {
            // Unreadable settings leave the defaults; that must not keep the loading screen up.
            try { settings.load() } finally { settingsLoaded.value = true }
        }
    }
}
