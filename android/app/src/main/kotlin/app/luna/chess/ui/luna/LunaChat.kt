package app.luna.chess.ui.luna

import app.luna.chess.core.EvidencePacket
import app.luna.chess.core.LastMoveRef
import app.luna.chess.core.Luna
import app.luna.chess.core.LunaCheck
import app.luna.chess.core.LunaEvent
import app.luna.chess.core.LunaMessage
import app.luna.chess.core.LunaMoveLink
import app.luna.chess.core.LunaRequest
import app.luna.chess.core.LunaToolUse
import app.luna.chess.core.model.Classification
import app.luna.chess.core.model.Side
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** A position a question is about. */
data class LunaPosition(val fen: String, val lastMove: LastMoveRef? = null)

/** What a screen wants to ask first: a button and its question. [at]: a played move is judged from before it. */
data class LunaTopic(val label: String, val question: String, val at: LunaPosition? = null)

/** Port of web/components/lunaTopics.ts. */
object LunaTopics {
    fun move(san: String, by: Side, verdict: Classification? = null, at: LunaPosition? = null): LunaTopic {
        // Always the colour, never "I": Luna mixes up the sides when it has to work out who "I" is.
        val said = when (verdict) {
            null -> ""
            Classification.BEST -> ", and it was the best move"
            Classification.ONLY_MOVE -> ", and it was the only good move"
            Classification.GOOD -> ", and it was marked a good move"
            Classification.INACCURACY -> ", and it was marked an inaccuracy"
            Classification.MISTAKE -> ", and it was marked a mistake"
            Classification.BLUNDER -> ", and it was marked a blunder"
        }
        val ask = when {
            verdict == null -> "Is it a good move, and was there something better?"
            verdict.isError -> "Why is it wrong, and what should ${by.label} have played instead?"
            else -> "Why does it work?"
        }
        return LunaTopic("Explain $san", "${by.label} played $san here$said. $ask", at)
    }

    fun human(san: String, isBest: Boolean) =
        LunaTopic("Why $san?", "Most players choose $san here. " + if (isBest) "Why is it the right move?" else "Why is it tempting, and what does it miss?")
}

enum class Speaker { PLAYER, LUNA, NOTE }

data class ChatMessage(
    val by: Speaker,
    val text: String,
    val links: List<LunaMoveLink> = emptyList(),
    val check: LunaCheck? = null,
    val tools: List<LunaToolUse> = emptyList(),
    val streaming: Boolean = false,
    /** Stopped before the end: shown, but never sent back to Luna as something it said. */
    val cut: Boolean = false,
)

data class ChatUi(
    val messages: List<ChatMessage> = emptyList(),
    val busy: Boolean = false,
    val status: String? = null,
    val error: String? = null,
    /** What Luna was told: "White is better · best Nf6". */
    val brief: String? = null,
    /** The conversation is about the position before the move on the board. */
    val beforeMove: Boolean = false,
) {
    fun asked(topic: LunaTopic) = messages.any { it.by == Speaker.PLAYER && it.text == topic.question }
}

/** One conversation with Luna about the position on the board; a new position starts a new one. */
class LunaChat(private val luna: Luna, private val scope: CoroutineScope, private val rating: () -> Int) {
    private val _state = MutableStateFlow(ChatUi())
    val state: StateFlow<ChatUi> = _state.asStateFlow()
    private var board: LunaPosition? = null
    private var about: LunaPosition? = null
    private var job: Job? = null

    /** The position the answers on the screen are about. */
    val fen: String? get() = (about ?: board)?.fen

    fun position(fen: String?, lastMove: LastMoveRef? = null) {
        val next = fen?.let { LunaPosition(it, lastMove) }
        if (next == board) return
        board = next
        clear()
    }

    fun clear() {
        job?.cancel(); job = null
        about = null
        _state.value = ChatUi()
    }

    fun stop() {
        job?.cancel(); job = null
        _state.update { s -> s.copy(busy = false, status = null, messages = s.messages.filter { !it.streaming || it.text.isNotBlank() }.map { if (it.streaming) it.copy(streaming = false, cut = true) else it }) }
    }

    /** Luna's own view of the position, without a question. */
    fun explainPosition() {
        if (_state.value.messages.isEmpty()) run(null, null)
    }

    fun ask(topic: LunaTopic) { if (!_state.value.asked(topic)) run(topic.question, topic.at) }

    fun ask(question: String) { question.trim().take(500).takeIf { it.isNotEmpty() }?.let { run(it, about) } }

    /** Asks the last question again after an error. */
    fun retry() {
        val messages = _state.value.messages
        val last = messages.lastOrNull()
        if (last?.by == Speaker.PLAYER) {
            _state.update { it.copy(messages = messages.dropLast(1)) }
            run(last.text, about)
        } else explainPosition()
    }

    private fun run(question: String?, at: LunaPosition?) {
        val target = at ?: board ?: return
        if (_state.value.busy) return
        // A question about another position starts its own conversation.
        val previous = if (at == about) _state.value.messages else emptyList()
        about = at
        val shown = if (question == null) previous else previous + ChatMessage(Speaker.PLAYER, question)
        _state.value = ChatUi(shown + ChatMessage(Speaker.LUNA, "", streaming = true), busy = true, status = "Reading the position…",
            brief = _state.value.brief.takeIf { previous.isNotEmpty() }, beforeMove = at != null)
        job = scope.launch {
            try {
                luna.talk(LunaRequest(target.fen, target.lastMove, question?.let { history(previous, it) }.orEmpty(), rating())).collect(::receive)
                check(_state.value.messages.none { it.streaming }) { "Luna stopped before finishing" }
                _state.update { it.copy(busy = false, status = null) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { s -> s.copy(busy = false, status = null, error = e.message ?: "Luna is unavailable", messages = s.messages.filter { !it.streaming }) }
            }
        }
    }

    private fun patch(change: (ChatMessage) -> ChatMessage) =
        _state.update { s -> s.copy(messages = s.messages.dropLast(1) + change(s.messages.last())) }

    private fun receive(e: LunaEvent) = when (e) {
        is LunaEvent.Status -> _state.update { it.copy(status = e.message) }
        is LunaEvent.Brief -> _state.update { it.copy(brief = "${e.assessment} · best ${e.bestMove}") }
        is LunaEvent.Tool -> patch { it.copy(tools = it.tools + e.use) }
        is LunaEvent.Token -> { _state.update { it.copy(status = null) }; patch { it.copy(text = it.text + e.text) } }
        LunaEvent.Retry -> patch { it.copy(text = "") }
        is LunaEvent.Done -> patch {
            if (e.repeat) ChatMessage(Speaker.NOTE, REPEAT_NOTE)
            else it.copy(text = e.text, links = e.links, check = e.check, streaming = false)
        }
    }

    companion object {
        val SUGGESTIONS = listOf("What's the plan here?", "Why is the best move best?", "What is threatened?", "What should I avoid?")
        const val REPEAT_NOTE = "Luna has nothing new to add to its answer above. Name a move, like “what if Nf6?”, and Luna will look at the position it leads to."

        /** Alternating turns ending with [question]; notes, cut answers and questions that got no answer are left out. */
        fun history(messages: List<ChatMessage>, question: String): List<LunaMessage> {
            val turns = ArrayList<LunaMessage>()
            for (m in messages) {
                if (m.by == Speaker.NOTE || m.streaming || m.cut || m.text.isBlank()) continue
                val turn = LunaMessage(m.by == Speaker.PLAYER, m.text)
                if (turns.lastOrNull()?.fromPlayer == turn.fromPlayer) turns[turns.lastIndex] = turn else turns += turn
            }
            if (turns.lastOrNull()?.fromPlayer == true) turns.removeAt(turns.lastIndex)
            turns += LunaMessage(true, question)
            return turns.takeLast(24)
        }
    }
}

data class EvidenceUi(val loading: Boolean = false, val packet: EvidencePacket? = null, val error: String? = null)
