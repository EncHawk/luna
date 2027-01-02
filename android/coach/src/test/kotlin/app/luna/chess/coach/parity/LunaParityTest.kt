package app.luna.chess.coach.parity

import app.luna.chess.coach.chess.Position
import app.luna.chess.coach.facts.Evidence
import app.luna.chess.coach.facts.EvidencePacket
import app.luna.chess.coach.json.JsJson
import app.luna.chess.coach.luna.ChatMessage
import app.luna.chess.coach.luna.ChatReply
import app.luna.chess.coach.luna.CheckResult
import app.luna.chess.coach.luna.GenerationOptions
import app.luna.chess.coach.luna.HumanData
import app.luna.chess.coach.luna.HumanMove
import app.luna.chess.coach.luna.InsightCheck
import app.luna.chess.coach.luna.LunaBrief
import app.luna.chess.coach.luna.LunaInsights
import app.luna.chess.coach.luna.LunaRuntime
import app.luna.chess.coach.luna.LunaToolbox
import app.luna.chess.coach.luna.LunaTurn
import app.luna.chess.coach.luna.MoveRef
import app.luna.chess.coach.luna.MoveRefs
import app.luna.chess.coach.luna.RatingTalk
import app.luna.chess.coach.luna.TalkEvent
import app.luna.chess.coach.luna.ToolCall
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Test

/** android/parity/luna.json: the prompts, checks, move links and conversations of the desktop's Luna, word for word. */
class LunaParityTest {
    private val fixture = Fixtures.load("luna.json")
    private fun rows(key: String) = Fixtures.list(fixture[key]).map { Fixtures.obj(it) }
    private fun strings(v: Any?) = Fixtures.list(v).map { it as String }

    private fun packet(file: String): EvidencePacket {
        val c = Fixtures.load(file)
        val request = Fixtures.obj(c["request"])
        val inputs = Fixtures.obj(c["inputs"])
        return Evidence.buildEvidencePacket(Position.fromStrictFen(request["fen"] as String), AnalysisShapes.analysis(inputs["analysis"])!!, request["move"] as String?,
            AnalysisShapes.probes(inputs["threats"]), AnalysisShapes.analysis(inputs["afterAnalysis"]))
    }

    private fun human(v: Any?): HumanData? = v?.let { Fixtures.obj(it) }?.let { h ->
        HumanData(Fixtures.list(h["moves"]).map { Fixtures.obj(it) }.map { HumanMove(it["uci"] as String, it["san"] as String, (it["prob"] as Number).toDouble()) }, strings(h["flags"]))
    }

    private fun message(m: ChatMessage) = mapOf("role" to m.role, "content" to m.content)
    private fun check(c: CheckResult) = mapOf("ok" to c.ok, "reasons" to c.reasons)
    private fun ref(r: MoveRef) = mapOf("id" to r.id, "start" to r.start, "end" to r.end, "san" to r.san, "fenBefore" to r.fenBefore, "line" to r.line, "lineSan" to r.lineSan, "role" to r.role)

    @Test
    fun promptsChecksLinksAndToolMoves() {
        val m = Mismatches("luna packets")
        var checked = 0
        for (row in rows("cases")) {
            if (row["terminal"] == true) continue
            val file = row["file"] as String
            val packet = packet(file)
            val human = human(row["human"])
            val brief = LunaBrief(packet, human, 1500)
            m.check("$file prompt", row["messages"], brief.messages.map(::message))
            m.check("$file chat prompt", row["chat"], listOf(message(LunaToolbox.chatPrompt(brief.features))))
            for (t in Fixtures.list(row["texts"]).map { Fixtures.obj(it) }) {
                val text = t["text"] as String
                m.check("$file insight check: $text", t["insight"], check(InsightCheck.checkReply(text, brief.features, true)))
                m.check("$file reply check: $text", t["reply"], check(InsightCheck.checkReply(text, brief.features, false)))
                m.check("$file links: $text", t["refs"], MoveRefs.find(text, packet, human).map(::ref))
            }
            for (p in Fixtures.list(row["play"]).map { Fixtures.obj(it) }) {
                val r = LunaToolbox.playRequest(brief.features.fen, p["moves"])
                m.check("$file play ${p["moves"]}", p["result"], buildMap {
                    put("played", r.played.map { mapOf("san" to it.san, "uci" to it.uci, "fenBefore" to it.fenBefore) }); put("fen", r.fen)
                    r.notLegal?.let { put("notLegal", mapOf("move" to it.move, "reason" to it.reason)) }
                })
            }
            checked++
        }
        check(checked > 40) { "only $checked packets" }
        m.assertNone()
    }

    @Test
    fun wordingHelpers() {
        val m = Mismatches("luna wording")
        for (row in rows("rating")) m.check(row["text"] as String, row["result"], RatingTalk.drop(row["text"] as String))
        for (row in rows("questions")) m.check(row["text"] as String, row["moves"], LunaToolbox.questionMoves(row["text"] as String))
        for (row in rows("repeats")) m.check("${row["a"]}", row["result"], LunaInsights.repeats(row["a"] as String, row["b"] as String))
        m.assertNone()
    }

    private class Script(replies: List<ChatReply>) : LunaRuntime {
        private val queue = ArrayDeque(replies)
        val sent = ArrayList<Triple<List<ChatMessage>, Double, Boolean>>()
        override val ready = true
        override val modelName = "Luna"
        override suspend fun ensureReady() = Unit
        override suspend fun chat(messages: List<ChatMessage>, options: GenerationOptions, onToken: suspend (String) -> Unit): ChatReply {
            sent += Triple(messages.toList(), options.temperature, options.tools.isNotEmpty())
            return (queue.removeFirstOrNull() ?: ChatReply("")).also { onToken(it.content) }
        }
    }

    @Test
    fun conversations() = runTest {
        val m = Mismatches("luna conversations")
        val start = packet("evidence/01-start.json")
        val byFen = rows("cases").filter { it["terminal"] != true }.map { packet(it["file"] as String) }.associateBy { it.position.fen }
        for (row in rows("talks")) {
            val name = row["name"] as String
            val script = Script(Fixtures.list(row["replies"]).map { Fixtures.obj(it) }.map { r ->
                ChatReply(r["content"] as String, (r["toolCalls"] as List<*>?).orEmpty().map { Fixtures.obj(it) }.map { ToolCall(it["name"] as String, Fixtures.obj(it["arguments"])) })
            })
            val history = Fixtures.list(row["history"]).map { Fixtures.obj(it) }.map { LunaTurn(it["role"] == "user", it["content"] as String) }
            val events = LunaInsights(script).talk(LunaBrief(start, null, 1500), history) { fen, _ ->
                LunaBrief(byFen[fen] ?: start.copy(position = start.position.copy(fen = fen)), null, 1500)
            }.toList()
            val expected = Fixtures.list(row["events"]).map { Fixtures.obj(it) }
            fun data(event: String) = expected.filter { it["event"] == event }.map { Fixtures.obj(it["data"]) }
            m.check("$name tools", data("tool"), events.filterIsInstance<TalkEvent.Tool>().map { t ->
                buildMap { put("label", t.label); t.notLegal?.let { put("notLegal", mapOf("move" to it.move, "reason" to it.reason)) } }
            })
            m.check("$name retries", data("retry"), events.filterIsInstance<TalkEvent.Retry>().map { mapOf("attempt" to it.attempt, "reasons" to it.reasons) })
            val done = events.filterIsInstance<TalkEvent.Done>().single()
            val want = data("done").single()
            m.check("$name text", want["text"], done.text)
            m.check("$name check", want["check"], check(done.check))
            m.check("$name links", want["moveRefs"], done.moveRefs.map(::ref))
            m.check("$name repeat", want["repeat"] ?: false, done.repeat)
            m.check("$name kind", want["kind"], if (done.insight) "insight" else "reply")
            // The prompts: same turns, temperatures and tool results. Tool-call turns differ only in transport shape.
            m.check("$name prompts", Fixtures.list(row["sent"]).map { Fixtures.obj(it) }.map { s ->
                listOf(s["temperature"], s["tools"], Fixtures.list(s["messages"]).map { Fixtures.obj(it) }.map { listOf(it["role"], it["content"]) })
            }, script.sent.map { (messages, temperature, tools) -> listOf(temperature, tools, messages.map { listOf(it.role, it.content) }) })
        }
        m.assertNone()
    }

    @Test
    fun numbersInToolResultsMatchJson() {
        check(JsJson.stringify(mapOf("moves" to listOf("Nf6"))) == """{"moves":["Nf6"]}""")
    }
}
