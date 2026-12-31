package app.luna.chess.services.cloud

import app.luna.chess.core.EvidencePacket
import app.luna.chess.core.Luna
import app.luna.chess.core.LunaEvent
import app.luna.chess.core.LunaRequest
import app.luna.chess.core.LunaState
import app.luna.chess.core.LunaStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import java.io.IOException

/**
 * Luna in the cloud, and the same model on this phone for players who downloaded it: it answers without internet, or
 * when the cloud fails before it said anything. [installed] is whether the model is here.
 */
class EitherLuna(private val cloud: Luna, private val phone: Luna, private val online: StateFlow<Boolean>, private val installed: StateFlow<Boolean>, scope: CoroutineScope) : Luna {
    private fun shown(online: Boolean, installed: Boolean, there: LunaStatus, here: LunaStatus) =
        if (online) there else if (installed) here else LunaStatus(LunaState.UNAVAILABLE, NEEDS)

    override val status: StateFlow<LunaStatus> = combine(online, installed, cloud.status, phone.status, ::shown)
        .stateIn(scope, SharingStarted.Eagerly, shown(online.value, installed.value, cloud.status.value, phone.status.value))

    override fun talk(request: LunaRequest): Flow<LunaEvent> = flow {
        if (online.value) {
            var answering = false
            var failed = false
            emitAll(
                cloud.talk(request).onEach { if (it is LunaEvent.Token || it is LunaEvent.Tool) answering = true }
                    .catch { e -> if (e is IOException && !answering && installed.value) failed = true else throw e },
            )
            if (!failed) return@flow
        }
        check(installed.value) { NEEDS }
        emitAll(phone.talk(request))
    }

    /** Only Stockfish's findings, so this works without internet and without the model. */
    override suspend fun evidence(fen: String): EvidencePacket {
        if (online.value) try { return cloud.evidence(fen) } catch (_: IOException) {}
        return phone.evidence(fen)
    }

    /** Only the model on this phone takes memory. */
    override suspend fun sleep() = phone.sleep()

    private companion object { const val NEEDS = "Luna needs the internet, or its model on this phone (Settings → Luna model)." }
}
