package app.luna.chess.coach.luna

import app.luna.chess.coach.facts.EvidencePacket
import app.luna.chess.coach.json.JsJson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.flow

data class ToolCall(val name: String, val arguments: Map<String, Any?>)

/** [role] is system, user, assistant or tool. */
data class ChatMessage(val role: String, val content: String, val toolCalls: List<ToolCall> = emptyList(), val toolName: String? = null)

data class GenerationOptions(val maxTokens: Int, val temperature: Double, val tools: List<Map<String, Any?>> = emptyList())
data class ChatReply(val content: String, val toolCalls: List<ToolCall> = emptyList())

/** The model behind Luna: llama-server on the phone, a script in tests. */
interface LunaRuntime {
    val ready: Boolean
    val modelName: String
    suspend fun ensureReady()
    /** One turn. [onToken] sees the text as it is generated; the reply carries the whole text and any tool calls. */
    suspend fun chat(messages: List<ChatMessage>, options: GenerationOptions, onToken: suspend (String) -> Unit = {}): ChatReply
}

data class LunaTurn(val fromPlayer: Boolean, val content: String)

/** One position's evidence, kept so follow-up questions never rerun the engine. */
class LunaBrief(val packet: EvidencePacket, val human: HumanData?, rating: Int) {
    val features: InsightFeatures = Features.fromPacket(packet, human, rating)
    val messages: List<ChatMessage> = Features.renderInsightPrompt(features)
}

sealed interface TalkEvent {
    data class Status(val message: String) : TalkEvent
    data class Brief(val assessment: String, val best: String, val depth: Int) : TalkEvent
    /** Luna asked the engine about a line; a move that could not be played says why. */
    data class Tool(val label: String, val notLegal: IllegalMove?) : TalkEvent
    /** Text streamed so far is dropped; another try follows. */
    data class Retry(val attempt: Int, val reasons: List<String>) : TalkEvent
    data class Token(val text: String) : TalkEvent
    data class Done(val insight: Boolean, val text: String, val moveRefs: List<MoveRef>, val check: CheckResult, val model: String, val repeat: Boolean) : TalkEvent
}

/**
 * Port of server/insights/luna.ts: Luna talking about one position. The brief is the prompt Luna was trained on;
 * every answer is checked against it and its moves become mini-board links.
 *
 * Phone difference: replies stream as they are generated (the desktop shows them once checked), and
 * [replyRetries] limits how often an unverified reply is tried again, because a phone answers far more slowly.
 */
class LunaInsights(
    private val runtime: LunaRuntime,
    private val maxTokens: Int = 320,
    private val temperature: Double = 0.3,
    private val replyRetries: Int = 2,
) {
    /** [briefAt] reaches other positions for the analyse tool. An empty [history] asks for the insight itself. */
    fun talk(brief: LunaBrief, history: List<LunaTurn>, briefAt: suspend (fen: String, lastMove: PlayedStep) -> LunaBrief): Flow<TalkEvent> = flow {
        if (!runtime.ready) {
            emit(TalkEvent.Status("Waking Luna…"))
            runtime.ensureReady()
        }
        val f = brief.features
        emit(TalkEvent.Brief(Features.assessment(f.eval), f.lines.first().san, f.depth))
        if (history.isEmpty()) insight(brief) else reply(brief, history, briefAt)
    }

    private suspend fun FlowCollector<TalkEvent>.ask(messages: List<ChatMessage>, temperature: Double, tools: Boolean = false): ChatReply {
        val options = GenerationOptions(maxTokens, temperature, if (tools) listOf(LunaToolbox.DECLARATION) else emptyList())
        return runtime.chat(messages, options) { if (it.isNotEmpty()) emit(TalkEvent.Token(it)) }
    }

    private suspend fun FlowCollector<TalkEvent>.insight(brief: LunaBrief) {
        var bestText = ""
        var bestCheck: CheckResult? = null
        for (attempt in 1..2) {
            if (attempt > 1) emit(TalkEvent.Retry(attempt, bestCheck?.reasons.orEmpty()))
            emit(TalkEvent.Status(if (attempt > 1) "Luna is taking another look…" else "Luna is thinking…"))
            val text = RatingTalk.drop(ask(brief.messages, if (attempt > 1) 0.6 else temperature).content.trim())
            val check = InsightCheck.checkReply(text, brief.features, insight = true)
            if (bestCheck == null || check.reasons.size < bestCheck.reasons.size) { bestText = text; bestCheck = check }
            if (check.ok) break
        }
        emit(TalkEvent.Done(true, bestText, MoveRefs.find(bestText, brief.packet, brief.human), bestCheck!!, runtime.modelName, repeat = false))
    }

    /** Luna never calculates: moves named in the question are analysed first, and Luna can ask for more lines itself. */
    private suspend fun FlowCollector<TalkEvent>.reply(brief: LunaBrief, history: List<LunaTurn>, briefAt: suspend (String, PlayedStep) -> LunaBrief) {
        val f = brief.features
        val reaches = ArrayList<ToolReach>()
        val illegal = HashSet<String>()
        val messages = ArrayList<ChatMessage>()
        messages += LunaToolbox.chatPrompt(f)
        history.mapTo(messages) { ChatMessage(if (it.fromPlayer) "user" else "assistant", it.content) }

        suspend fun analyse(moves: Any?): String {
            val asked = (moves as? List<*>).orEmpty().joinToString(" ")
            emit(TalkEvent.Status("Checking ${asked.ifEmpty { "the position" }}…"))
            val request = LunaToolbox.playRequest(f.fen, moves)
            val sans = request.played.map { it.san }
            var reached: LunaBrief? = brief
            var over = ""
            request.played.lastOrNull()?.let { last ->
                reached = try {
                    briefAt(request.fen, last)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    over = e.message ?: "The game is over."
                    null
                }
            }
            request.notLegal?.let { illegal += InsightCheck.strip(it.move) }
            val result = reached?.features?.let { r ->
                reaches += ToolReach(request.played, r)
                LunaToolbox.analysisResult(f.fen, sans, r, LunaToolbox.notes(r), request.notLegal)
            } ?: linkedMapOf("turn" to null, "played" to LunaToolbox.movesFrom(f.fen, sans), "gameOver" to over)
            emit(TalkEvent.Tool(if (sans.isEmpty()) "" else Features.numbered(sans, f.turn, f.fullmove), request.notLegal))
            return JsJson.stringify(result)
        }

        // Moves the player named are always analysed, whether or not Luna would have asked.
        val named = history.lastOrNull()?.takeIf { it.fromPlayer }?.let { LunaToolbox.questionMoves(it.content) }.orEmpty()
        if (named.isNotEmpty() && (named[0].length > 2 || LunaToolbox.playRequest(f.fen, named.take(1)).played.isNotEmpty())) {
            val content = analyse(named)
            messages += ChatMessage("assistant", "", listOf(ToolCall(LunaToolbox.ANALYSE, mapOf("moves" to named))))
            messages += ChatMessage("tool", content, toolName = LunaToolbox.ANALYSE)
        }
        val earlier = history.filterNot { it.fromPlayer }.map { it.content }
        emit(TalkEvent.Status("Luna is thinking…"))
        var text = ""
        for (round in 0..MAX_TOOL_ROUNDS) {
            val last = round == MAX_TOOL_ROUNDS
            val answer = ask(messages, temperature, tools = !last)
            if (answer.toolCalls.isEmpty() || last) { text = RatingTalk.drop(answer.content.trim()); break }
            messages += ChatMessage("assistant", answer.content, answer.toolCalls)
            for (call in answer.toolCalls) {
                val content = if (call.name == LunaToolbox.ANALYSE) analyse(call.arguments["moves"]) else JsJson.stringify(mapOf("error" to "Unknown tool ${call.name}"))
                messages += ChatMessage("tool", content, toolName = call.name)
            }
            emit(TalkEvent.Status("Luna is thinking…"))
        }
        fun repeated(answer: String) = earlier.any { repeats(it, answer) }
        var repeat = repeated(text)
        if (repeat || text.isEmpty()) {
            emit(TalkEvent.Retry(2, listOf(if (text.isEmpty()) "empty answer" else "repeats an earlier answer")))
            val again = RatingTalk.drop(ask(messages, 0.8).content.trim())
            if (again.isNotEmpty() && !repeated(again)) { text = again; repeat = false } else if (text.isEmpty()) text = again
        }
        val extra = LunaToolbox.reachedLines(f.fen, reaches)
        val widened = f.copy(lines = f.lines + extra)
        // A move the tool reported as illegal may be named: saying it cannot be played is the point.
        fun check(answer: String): CheckResult {
            val reasons = InsightCheck.checkReply(answer, widened, insight = false).reasons.filterNot { r ->
                NOT_IN_LINES.find(r)?.let { InsightCheck.strip(it.groupValues[1]) in illegal } == true
            }
            return CheckResult(reasons.isEmpty(), reasons)
        }
        var verdict = check(text)
        var attempt = 2
        while (attempt <= 1 + replyRetries && text.isNotEmpty() && !repeat && !verdict.ok) {
            emit(TalkEvent.Retry(attempt, verdict.reasons))
            emit(TalkEvent.Status("Luna is taking another look…"))
            val again = RatingTalk.drop(ask(messages, if (attempt == 2) 0.6 else 0.8).content.trim())
            val second = check(again)
            if (again.isNotEmpty() && second.reasons.size < verdict.reasons.size && !repeated(again)) { text = again; verdict = second }
            attempt++
        }
        emit(TalkEvent.Done(false, text, MoveRefs.find(text, brief.packet, brief.human, extra), verdict, runtime.modelName, repeat))
    }

    companion object {
        private const val MAX_TOOL_ROUNDS = 3
        private val NOT_IN_LINES = Regex("""^move (\S+) is not in the lines""")
        private val WORD = Regex("[a-z0-9+#=-]+")
        private fun words(text: String) = WORD.findAll(text.lowercase()).map { it.value }.toSet()

        /** Near-identical answers: the same opening or most of the same words. */
        fun repeats(earlier: String, text: String): Boolean {
            if (text.isEmpty()) return false
            if (earlier.take(80).trim() == text.take(80).trim()) return true
            val a = words(earlier)
            val b = words(text)
            return b.count { it in a }.toDouble() / maxOf(1, (a + b).size) >= 0.7
        }

        /**
         * The turns Luna sees: from its first answer on. A first question that names moves goes straight to the chat;
         * an open one gets the insight, which is what Luna would say anyway (server/http/handlers/luna.ts).
         */
        fun conversation(history: List<LunaTurn>): List<LunaTurn> {
            val first = history.indexOfFirst { !it.fromPlayer }
            if (first >= 0) return history.drop(first)
            val question = history.lastOrNull()?.content ?: return emptyList()
            return if (LunaToolbox.questionMoves(question).isNotEmpty()) history.takeLast(1) else emptyList()
        }
    }
}
