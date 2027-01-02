package app.luna.chess.engine.parity

import app.luna.chess.engine.uci.FakeUciTransport
import app.luna.chess.engine.uci.Fakes
import app.luna.chess.engine.uci.UciParser
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Test

/** parity/uci/parser.json and transcripts.json: the UCI parser and the scripted fake engine match the desktop. */
class UciParityTest {
    private val parser = Fixtures.load("uci/parser.json")
    private val transcripts = Fixtures.load("uci/transcripts.json")

    @Test
    fun `parser rows match the desktop`() {
        val m = Mismatches("uci/parser.json")
        for (row in Fixtures.list(parser["info"]).map(Fixtures::obj)) {
            val line = row["line"] as String
            m.check("info '$line'", row["result"], UciParser.parseInfoLine(line)?.let(EngineJson::info))
        }
        for (row in Fixtures.list(parser["bestmove"]).map(Fixtures::obj)) {
            val line = row["line"] as String
            m.check("bestmove '$line'", row["result"], UciParser.parseBestMoveLine(line)?.let(EngineJson::bestMove))
        }
        for (row in Fixtures.list(parser["id"]).map(Fixtures::obj)) {
            val line = row["line"] as String
            m.check("id '$line'", row["result"], UciParser.parseIdLine(line)?.let(EngineJson::id))
        }
        for (row in Fixtures.list(parser["stockfishVersion"]).map(Fixtures::obj)) {
            val name = row["name"] as String
            m.check("stockfishVersion '$name'", row["result"], UciParser.stockfishVersion(name))
        }
        for (row in Fixtures.list(parser["isUciMove"]).map(Fixtures::obj)) {
            val value = row["value"] as String
            m.check("isUciMove '$value'", row["result"], UciParser.isUciMove(value))
        }
        m.assertNone()
    }

    /**
     * Replays every desktop transcript into [FakeUciTransport]: each step's output must match line for line, with
     * nothing extra during a quiet window, and the process must exit with the recorded code.
     */
    @Test
    fun `fake engine reproduces every desktop transcript`() = runBlocking<Unit> {
        val m = Mismatches("uci/transcripts.json")
        for (t in Fixtures.list(transcripts["transcripts"]).map(Fixtures::obj)) {
            val mode = t["mode"] as String
            val fake = FakeUciTransport(mode)
            val out = Channel<String>(Channel.UNLIMITED)
            val reader = CoroutineScope(Dispatchers.Default)
            reader.launch { fake.lines.collect { out.send(it) } }
            try {
                for ((index, step) in Fixtures.list(t["steps"]).map(Fixtures::obj).withIndex()) {
                    val command = step["command"] as String
                    val expected = Fixtures.list(step["output"])
                    fake.send(command)
                    val got = ArrayList<String>()
                    for (i in expected.indices) got += withTimeoutOrNull(2_000) { out.receive() } ?: break
                    withTimeoutOrNull(QUIET_MS) { out.receive() }?.let { got += it }
                    m.check("$mode step $index '$command'", expected, got)
                }
                if (fake.isAlive) fake.send("quit")
                val code = withTimeoutOrNull(2_000) { fake.awaitExit() }
                m.check("$mode exit code", t["exitCode"], code)
            } finally {
                fake.kill()
                reader.cancel()
            }
        }
        m.assertNone()
    }

    @Test
    fun `client handshake matches the desktop`() = runBlocking<Unit> {
        val fakes = Fakes()
        fakes.engine.start()
        try {
            val m = Mismatches("uci/transcripts.json clientHandshake")
            m.check("handshake", transcripts["clientHandshake"], fakes.commands())
            m.assertNone()
        } finally {
            fakes.engine.kill()
        }
    }

    private companion object {
        /** Longer than any scripted delay that follows a step (stop answers after 30 ms). */
        const val QUIET_MS = 60L
    }
}
