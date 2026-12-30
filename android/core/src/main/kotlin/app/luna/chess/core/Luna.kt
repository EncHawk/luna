package app.luna.chess.core

import app.luna.chess.core.model.Side
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/**
 * Talking to Luna, the fine-tuned model, about one position (the desktop's `/api/luna`). The engine writes the brief,
 * Luna writes every word, and each answer is checked against the engine before [LunaEvent.Done].
 */
interface Luna {
    val status: StateFlow<LunaStatus>

    /** Streams one answer. Cancelling the collector stops Luna. Failures are thrown with a message for the player. */
    fun talk(request: LunaRequest): Flow<LunaEvent>

    /** The engine's facts and threat probes for a position (the Evidence sheet). */
    suspend fun evidence(fen: String): EvidencePacket

    /** Frees the model's memory now; the next question loads it again. */
    suspend fun sleep()
}

data class LastMoveRef(val fenBefore: String, val uci: String)
data class LunaMessage(val fromPlayer: Boolean, val text: String)

/** [history] alternates and ends with the player's question; empty asks for Luna's own view of the position. */
data class LunaRequest(val fen: String, val lastMove: LastMoveRef? = null, val history: List<LunaMessage> = emptyList(), val rating: Int = 1500)

/** A move Luna named: characters [start] until [end] of the answer, and the line it starts for the mini-board. */
data class LunaMoveLink(val start: Int, val end: Int, val san: String, val fenBefore: String, val lineUci: List<String>, val lineSan: List<String>)
data class LunaCheck(val ok: Boolean, val reasons: List<String> = emptyList())
/** An engine check Luna made for its answer; [problem] says why a move could not be played. */
data class LunaToolUse(val line: String, val problem: String? = null)

sealed interface LunaEvent {
    data class Status(val message: String) : LunaEvent
    data class Brief(val assessment: String, val bestMove: String) : LunaEvent
    data class Tool(val use: LunaToolUse) : LunaEvent
    data class Token(val text: String) : LunaEvent
    /** Drop the text streamed so far; Luna is trying again. */
    data object Retry : LunaEvent
    /** The checked answer, replacing the streamed text. [repeat]: it only says again what an earlier answer said. */
    data class Done(val text: String, val links: List<LunaMoveLink>, val check: LunaCheck, val repeat: Boolean = false) : LunaEvent
}

/** Kept only because the desktop settings table has it; the phone always uses Luna. */
enum class NarratorMode { TEMPLATE, HYBRID, MODEL }

/** ASLEEP: not loaded yet, or unloaded to free memory. UNAVAILABLE: cannot load; [LunaStatus.reason] says why. */
enum class LunaState { ASLEEP, LOADING, READY, UNAVAILABLE, ERROR }

data class LunaStatus(val state: LunaState = LunaState.ASLEEP, val reason: String? = null)

data class Fact(val id: String, val type: String, val text: String, val salience: Int)

data class EvidencePacket(
    val phase: String,
    val depth: Int,
    val engine: String,
    val threatBefore: ThreatProbe,
    val threatAfter: ThreatProbe,
    val facts: Map<Side, List<Fact>>,
    val raw: String,
)
