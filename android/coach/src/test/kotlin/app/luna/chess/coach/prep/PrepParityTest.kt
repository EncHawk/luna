package app.luna.chess.coach.prep

import app.luna.chess.coach.Constants
import app.luna.chess.coach.chess.Color
import app.luna.chess.coach.chess.Position
import app.luna.chess.coach.parity.Fixtures.list
import app.luna.chess.coach.parity.Fixtures.obj
import app.luna.chess.coach.parity.Json
import app.luna.chess.coach.parity.Mismatches
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The studio's lookups compared with recordings of the desktop (resources/prep/desktop-prep.ts writes them). */
class PrepParityTest {
    private val desktop = obj(Json.parse(checkNotNull(javaClass.getResource("/prep/desktop-prep.json")).readText()))
    private val book = Book.bundled

    private fun check(name: String, body: (Mismatches) -> Unit) = Mismatches(name).also(body).assertNone()
    private fun strings(v: Any?) = list(v).map { it as String }
    private fun chapter(id: String, title: String, pgn: String) = PrepTrees.importPgn("[ChapterName \"$title\"]\n\n$pgn *", "study", null).single().copy(id = id)
    private fun leaves(chapter: Chapter) = chapter.arrivals.filter { it.node.children.isEmpty() }.map { it.sans.joinToString(" ") }

    @Test fun theBundledBookIsTheVendoredOne() {
        val vendored = Book.parse(File(System.getProperty("luna.openings.tsv")).readText())
        assertEquals("run :coach:generateOpeningsTable", vendored.write(), book.write())
        assertEquals((desktop["lines"] as Number).toInt(), book.lines.size)
        assertEquals((desktop["positions"] as Number).toInt(), book.positions)
        val last = obj(desktop["lastLine"])
        assertEquals(BookLine(last["id"] as String, last["eco"] as String, last["name"] as String, strings(last["uci"]), strings(last["sans"])), book.lines.last())
    }

    @Test fun positionsOfferTheSameMovesAndNames() = check("theory") { m ->
        for (e in list(desktop["at"]).map(::obj)) {
            val at = book.at(PrepFen.key(e["fen"] as String))
            m.check("known ${e["fen"]}", e["known"], at != null)
            m.check("names ${e["fen"]}", list(e["names"]).map { obj(it)["name"] }, at?.names.orEmpty())
            m.check("moves ${e["fen"]}", e["moves"], at?.moves.orEmpty().map { mapOf("uci" to it.uci, "san" to it.san, "names" to it.names.take(5)) })
        }
    }

    @Test fun startersAndTheirChapters() = check("starters") { m ->
        val mine = Starters.of(book)
        m.check("cards", desktop["starters"], mine.map { mapOf("label" to it.label, "side" to it.side.code, "uci" to it.uci, "sans" to it.sans) })
        for ((seed, starter) in list(desktop["seeds"]).map(::obj).zip(mine)) {
            val label = starter.label
            m.check("$label id", seed["id"], starter.chapter.id)
            m.check("$label lines", seed["leaves"], leaves(starter.chapter))
            assertEquals("the main line runs through the card's moves", starter.uci, PrepTrees.mainContinuation(starter.chapter.children, emptyList()).take(6))
        }
    }

    @Test fun sharedPositions() = check("transpositions") { m ->
        val theirs = chapter("theirs", "Theirs", desktop["theirs"] as String)
        for (case in list(desktop["shared"]).map(::obj)) {
            val mine = chapter("mine", "Mine", case["pgn"] as String)
            val index = (mine.arrivals + theirs.arrivals).groupBy { it.key }
            val hits = Transpositions.find(book, mine, index, Transpositions.queries(mine, strings(case["path"]), emptyList()))
            m.check(case["pgn"] as String, case["hits"], hits.map { h ->
                mapOf("fen" to h.fen, "kind" to h.kind, "where" to h.where, "name" to h.name, "uci" to h.uci, "san" to h.sans,
                    "covered" to h.covered?.let { mapOf("chapterId" to it.chapter.id, "path" to it.path) },
                    "uncovered" to h.newMoves.map { mapOf("uci" to it.uci, "san" to it.san, "names" to it.names) })
            })
        }
    }

    @Test fun variations() = check("variations") { m ->
        for (case in list(desktop["variations"]).map(::obj)) {
            val groups = Variations.groups(chapter("v", "V", case["pgn"] as String), strings(case["path"]), book, emptyList())
            m.check(case["pgn"] as String, case["groups"], groups.map { g ->
                mapOf("path" to g.path, "after" to g.after, "branches" to g.branches.map { mapOf("source" to it.source, "uci" to it.uci, "san" to it.sans, "summary" to it.summary, "namedAs" to it.namedAs) })
            })
        }
    }

    @Test fun insightsAndNaturalMoves() = check("insights") { m ->
        for (case in list(desktop["insights"]).map(::obj)) {
            val position = Position.fromStrictFen(case["fen"] as String)
            m.check("${case["fen"]}", case["items"], PrepInsights.middlegame(position).map { mapOf("id" to it.id, "kind" to it.kind, "text" to it.text, "squares" to it.squares) })
            m.check("natural ${case["fen"]}", case["natural"], PrepInsights.natural(position, emptyList())?.uci)
        }
    }

    @Test fun searchIgnoresCaseAccentsAndWordOrder() {
        assertTrue(book.search("  ", 50).isEmpty())
        assertEquals(book.search("Grünfeld", 500).map { it.id }, book.search("grunfeld", 500).map { it.id })
        assertTrue(book.search("najdorf sicilian b90", 50).let { l -> l.isNotEmpty() && l.all { it.eco == "B90" } })
        assertEquals(7, book.search("sicilian", 7).size)
        assertEquals("e4", book.at(PrepFen.key(Constants.START_FEN))!!.moves.maxBy { it.names.size }.san)
        assertEquals("other move orders reach a position too", Color.BLACK, Starters.of(book).first { it.label == "Dutch" }.side)
    }

    @Test fun phasesAndOutlines() {
        fun outline(fen: String, settled: Boolean = true) = Variations.outline(Position.fromStrictFen(fen), settled)
        assertEquals("opening", outline(Constants.START_FEN).phase)
        assertEquals("opening", outline("r1bq1rk1/pp2bppp/2n1pn2/2pp4/3P4/2PBPN2/PP1N1PPP/R1BQ1RK1 w - - 0 9").phase)
        assertEquals("middlegame", outline("r1bq1rk1/pp2bppp/2n1pn2/2pp4/3P4/2PBPN2/PP1N1PPP/R1BQ1RK1 w - - 0 15").phase)
        outline("r1b2rk1/pp2bppp/2n1pn2/2pp4/3P4/2PBPN2/PP1N1PPP/R1B2RK1 w - - 0 15").let { assertEquals("middlegame", it.phase); assertTrue(it.queensOff) }
        assertEquals("endgame", outline("2r3k1/pp3ppp/4p3/8/8/4P3/PP3PPP/2R3K1 w - - 0 30").phase)
        assertTrue(outline("r1bq1rk1/pp2bppp/2n1pn2/8/3P4/2N1BN2/PP2BPPP/R2Q1RK1 w - - 0 12").summary.contains("isolated queen pawn (White)"))
        val bishops = "4k3/8/8/8/8/8/PPPP4/2B1KB2 w - - 0 30"
        assertEquals(listOf("White is 4 pawns up", "White has the bishop pair"), outline(bishops).imbalances)
        assertTrue("nothing is claimed mid-exchange", outline(bishops, settled = false).imbalances.isEmpty())
    }
}
