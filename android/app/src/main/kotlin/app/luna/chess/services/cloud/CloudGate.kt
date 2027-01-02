package app.luna.chess.services.cloud

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import app.luna.chess.coach.analysis.AnalysisResult
import app.luna.chess.core.AnalysisUpdate
import app.luna.chess.core.EngineAnalysis
import app.luna.chess.core.EngineState
import app.luna.chess.core.EngineStatus
import app.luna.chess.core.ThreatProbe
import app.luna.chess.services.Searches
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.IOException

/** Whether Android has a network that really reaches the internet, not just a Wi-Fi name. */
class Connectivity(context: Context) {
    private val manager = context.getSystemService(ConnectivityManager::class.java)
    private val _online = MutableStateFlow(reaches(manager.getNetworkCapabilities(manager.activeNetwork)))
    val online: StateFlow<Boolean> = _online.asStateFlow()

    init {
        manager.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) { _online.value = reaches(capabilities) }
            override fun onLost(network: Network) { _online.value = false }
        })
    }

    private fun reaches(c: NetworkCapabilities?) = c?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
}

/**
 * Decides who searches: the cloud, or without internet the Stockfish on this phone. A cloud that fails although there
 * is internet counts as closed for [retryMillis], so the phone does not wait for it at every position.
 */
class CloudGate(val online: StateFlow<Boolean>, private val scope: CoroutineScope, private val retryMillis: Long = 60_000) {
    private val broken = MutableStateFlow(false)
    private var mending: Job? = null

    val open: StateFlow<Boolean> = combine(online, broken) { on, bad -> on && !bad }.stateIn(scope, SharingStarted.Eagerly, online.value)
    /** [open] as of now; the flow follows a moment later. */
    val isOpen: Boolean get() = online.value && !broken.value

    init { scope.launch { online.collect { if (it) broken.value = false } } }

    @Synchronized fun failed() {
        if (!online.value) return // the cloud is not to blame, and may be used as soon as the internet is back
        broken.value = true
        mending?.cancel()
        mending = scope.launch { delay(retryMillis); broken.value = false }
    }
}

/**
 * The searches of game reviews. Both sides run the same Stockfish version with one thread and a clean hash, so a review
 * may change sides at any position and still comes out the same.
 */
class GatedSearches(private val cloud: Searches, private val phone: Searches, private val gate: CloudGate) : Searches by phone {
    override suspend fun review(fen: String, depth: Int, multipv: Int): AnalysisResult {
        if (gate.isOpen) try { return cloud.review(fen, depth, multipv) } catch (_: IOException) { gate.failed() }
        return phone.review(fen, depth, multipv)
    }

    override fun game(fens: List<String>, depth: Int, multipv: Int, turn: suspend () -> Unit): Flow<AnalysisResult> = flow {
        var done = 0
        while (done < fens.size) {
            if (gate.isOpen) {
                whileOnline(cloud.game(fens.drop(done), depth, multipv, turn))
                    .catch { e -> if (e is IOException) gate.failed() else throw e }
                    .collect { emit(it); done++ }
            } else {
                turn()
                // The wait for its turn may have been long enough for the internet to come back.
                if (!gate.isOpen) { emit(phone.review(fens[done], depth, multipv)); done++ }
            }
        }
    }

    /** A phone whose Stockfish fails leaves the rest to [game]. */
    override fun gameOnPhone(fens: List<String>, depth: Int, multipv: Int, turn: suspend () -> Unit): Flow<AnalysisResult> = flow {
        var done = 0
        var failed = false
        phone.game(fens, depth, multipv, turn).catch { failed = true }.collect { emit(it); done++ }
        if (failed) emitAll(game(fens.drop(done), depth, multipv, turn))
    }

    /** A connection that dies quietly is only noticed after most of a minute; Android knows at once. */
    private fun whileOnline(results: Flow<AnalysisResult>): Flow<AnalysisResult> = channelFlow {
        val watch = launch { gate.online.first { !it }; close(IOException("No internet connection")) }
        results.collect { send(it) }
        watch.cancel()
    }
}

/** The Analyze tab's engine: the cloud, or without it the Stockfish on this phone. */
class GatedEngineAnalysis(private val cloud: EngineAnalysis, private val phone: EngineAnalysis, private val gate: CloudGate, scope: CoroutineScope) : EngineAnalysis by phone {
    /** An old failure of the cloud does not matter: the next search tries again and has the phone behind it. */
    private fun shown(open: Boolean, there: EngineStatus, here: EngineStatus) =
        if (!open) here else if (there.state == EngineState.OFFLINE) there.copy(state = EngineState.READY, error = null) else there

    override val status: StateFlow<EngineStatus> = combine(gate.open, cloud.status, phone.status, ::shown)
        .stateIn(scope, SharingStarted.Eagerly, shown(gate.isOpen, cloud.status.value, phone.status.value))

    override fun analyze(fen: String, depth: Int, multiPv: Int): Flow<AnalysisUpdate> = flow {
        if (gate.isOpen) {
            var failed = false
            emitAll(cloud.analyze(fen, depth, multiPv).catch { e -> if (e is IOException) { gate.failed(); failed = true } else throw e })
            if (!failed) return@flow
        }
        emitAll(phone.analyze(fen, depth, multiPv))
    }

    override suspend fun threat(fen: String): ThreatProbe {
        if (gate.isOpen) try { return cloud.threat(fen) } catch (_: IOException) { gate.failed() }
        return phone.threat(fen)
    }
}
