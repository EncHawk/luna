package app.luna.chess.services

import app.luna.chess.coach.chess.Color
import app.luna.chess.coach.chess.Position
import app.luna.chess.coach.facts.PacketLastMove
import app.luna.chess.coach.json.JsJson
import app.luna.chess.coach.luna.LunaBrief
import app.luna.chess.coach.luna.LunaInsights
import app.luna.chess.coach.luna.LunaRuntime
import app.luna.chess.coach.luna.LunaToolbox
import app.luna.chess.coach.luna.LunaTurn
import app.luna.chess.coach.luna.TalkEvent
import app.luna.chess.core.EvidencePacket
import app.luna.chess.core.Fact
import app.luna.chess.core.LastMoveRef
import app.luna.chess.core.Luna
import app.luna.chess.core.LunaCheck
import app.luna.chess.core.LunaEvent
import app.luna.chess.core.LunaMessage
import app.luna.chess.core.LunaMoveLink
import app.luna.chess.core.LunaRequest
import app.luna.chess.core.LunaState
import app.luna.chess.core.LunaStatus
import app.luna.chess.core.LunaToolUse
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch

/** Port of server/http/handlers/luna.ts: the engine's brief for the position, then Luna's checked answer. */
class LocalLunaCoach(
    private val searches: Searches,
    private val runtime: LunaRuntime,
    override val status: StateFlow<LunaStatus>,
    private val unload: suspend () -> Unit,
    private val io: CoroutineDispatcher,
    /** Luna may wake while Stockfish still reads the position. Not on the phone, where both want the same processor. */
    private val wakeEarly: Boolean = false,
) : Luna {
    private val insights = LunaInsights(runtime)
    private val briefs = object : LinkedHashMap<String, LunaBrief>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, LunaBrief>) = size > 64
    }

    private suspend fun briefFor(fen: String, lastMove: LastMoveRef?, rating: Int): LunaBrief {
        val key = listOf(fen, lastMove?.fenBefore, lastMove?.uci, rating).joinToString("|")
        synchronized(briefs) { briefs[key] }?.let { return it }
        // Luna was trained on depth 18 with three lines, whatever the board's own settings are.
        var packet = searches.evidence(fen, DEPTH, MULTIPV)
        require(packet.lines.isNotEmpty()) { "The game is over in that position, so there is nothing left to explain" }
        lastMove?.let { last ->
            val before = Position.fromStrictFen(last.fenBefore)
            val move = before.legalMoves().firstOrNull { it.uci == last.uci }
            if (move != null && before.play(move.uci).fen() == packet.position.fen) packet = packet.copy(lastMove = PacketLastMove(before.fen(), move))
        }
        return LunaBrief(packet, null, rating).also { synchronized(briefs) { briefs[key] = it } }
    }

    override fun talk(request: LunaRequest): Flow<LunaEvent> = flow {
        // Say at once that the model is missing, before spending half a minute of engine time.
        status.value.takeIf { !runtime.ready && it.state == LunaState.UNAVAILABLE }?.reason?.let { throw IllegalStateException(it) }
        emit(LunaEvent.Status("Reading the position…"))
        val brief = coroutineScope {
            // A failure shows when the question itself needs Luna.
            val waking = if (wakeEarly && !runtime.ready) launch { runCatching { runtime.ensureReady() } } else null
            try { briefFor(request.fen, request.lastMove, request.rating) } catch (e: Throwable) { waking?.cancel(); throw e }
        }
        insights.talk(brief, history(request.history)) { fen, last -> briefFor(fen, LastMoveRef(last.fenBefore, last.uci), request.rating) }.collect { e ->
            emit(when (e) {
                is TalkEvent.Status -> LunaEvent.Status(e.message)
                is TalkEvent.Brief -> LunaEvent.Brief(e.assessment, e.best)
                is TalkEvent.Tool -> LunaEvent.Tool(LunaToolUse(e.label, e.notLegal?.let { "${it.move}: ${it.reason}" }))
                is TalkEvent.Retry -> LunaEvent.Retry
                is TalkEvent.Token -> LunaEvent.Token(e.text)
                is TalkEvent.Done -> LunaEvent.Done(e.text, e.moveRefs.map { LunaMoveLink(it.start, it.end, it.san, it.fenBefore, it.line, it.lineSan) },
                    LunaCheck(e.check.ok, e.check.reasons), e.repeat)
            })
        }
    }.flowOn(io)

    override suspend fun evidence(fen: String): EvidencePacket {
        val p = searches.evidence(fen, DEPTH, MULTIPV)
        return EvidencePacket(
            phase = p.position.phase, depth = p.meta.depth, engine = p.meta.engine, threatBefore = p.threats.threatBefore.core(), threatAfter = p.threats.threatAfter.core(),
            facts = Color.entries.associate { c -> c.side() to p.facts[c].orEmpty().map { Fact(it.id, it.type, it.text, it.salience) } }, raw = JsJson.stringify(p),
        )
    }

    override suspend fun sleep() = unload()

    internal companion object {
        const val DEPTH = 18
        const val MULTIPV = 3

        /**
         * The conversation always starts with something Luna said. A first question that names moves goes straight to
         * the chat; an open one ("what's going on?") gets Luna's own view, which is what it would say anyway.
         */
        fun history(turns: List<LunaMessage>): List<LunaTurn> {
            val first = turns.indexOfFirst { !it.fromPlayer }
            val question = turns.lastOrNull()?.takeIf { it.fromPlayer }?.text.orEmpty()
            val kept = if (first >= 0) turns.drop(first) else if (LunaToolbox.questionMoves(question).isNotEmpty()) turns.takeLast(1) else emptyList()
            return kept.map { LunaTurn(it.fromPlayer, it.text) }
        }
    }
}
