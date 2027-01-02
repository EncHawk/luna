package app.luna.chess.coach.prep

import app.luna.chess.coach.Constants
import app.luna.chess.coach.chess.Color
import app.luna.chess.coach.json.JsJson
import kotlin.math.abs

/** An opening to pick: its main line, three moves deep for each side. */
class Starter(val label: String, val side: Color, val uci: List<String>, val sans: List<String>, chapter: () -> Chapter) {
    /** Built when the opening is picked. */
    val chapter: Chapter by lazy(chapter)
}

/** Port of server/prep/seeds.ts: the pickable openings and the chapter each one opens. */
object Starters {
    private const val PLIES = 6
    private const val LINES = 8

    private val FAMILIES: List<Pair<String, Regex>> = listOf(
        "Ruy Lopez" to "Ruy Lopez", "Italian" to "Italian Game", "Scotch" to "Scotch Game",
        "Sicilian Najdorf" to "Sicilian Defense: Najdorf", "Sicilian Dragon" to "Sicilian Defense: Dragon",
        "Sicilian Sveshnikov" to "Sicilian Defense: Lasker-Pelikan.*Sveshnikov", "Sicilian Taimanov" to "Sicilian Defense: Taimanov",
        "French" to "French Defense", "Caro-Kann" to "Caro-Kann Defense", "Scandinavian" to "Scandinavian Defense", "Pirc" to "Pirc Defense",
        "Queen's Gambit Declined" to "Queen's Gambit Declined", "Queen's Gambit Accepted" to "Queen's Gambit Accepted",
        "Slav" to "Slav Defense", "Semi-Slav" to "Semi-Slav Defense", "Nimzo-Indian" to "Nimzo-Indian Defense",
        "Queen's Indian" to "Queen's Indian Defense", "King's Indian" to "King's Indian Defense", "Grünfeld" to "Grünfeld Defense",
        "Benoni" to "(?:Modern Benoni|Benoni Defense)", "Dutch" to "Dutch Defense",
        "London" to "(?:London System|Queen's Pawn Game:.*London|Indian Defense: London)", "Catalan" to "Catalan Opening",
        "English" to "English Opening", "Réti" to "Réti Opening", "Petrov" to "(?:Russian Game|Russian Defense|Petrov)", "Vienna" to "Vienna Game",
        "King's Indian Attack" to "King's Indian Attack",
    ).map { (label, name) -> label to Regex("^$name") }

    private val BLACK = setOf(
        "Sicilian Najdorf", "Sicilian Dragon", "Sicilian Sveshnikov", "Sicilian Taimanov", "French", "Caro-Kann", "Scandinavian", "Pirc",
        "Queen's Gambit Declined", "Queen's Gambit Accepted", "Slav", "Semi-Slav", "Nimzo-Indian", "Queen's Indian", "King's Indian", "Grünfeld", "Benoni", "Dutch", "Petrov",
    )

    /** The book has no play frequencies, so counting its named lines picks a sideline for these. */
    private val MAIN = mapOf("Caro-Kann" to "e4 c6 d4 d5 Nc3 dxe4", "Scandinavian" to "e4 d5 exd5 Qxd5 Nc3 Qa5", "London" to "d4 d5 Nf3 Nf6 Bf4", "Réti" to "Nf3 d5 c4")

    /** The study that holds picked openings for a side; the ids are the desktop's. */
    fun studyId(side: Color?): String = if (side == null) "prep-lines" else "prep-seed-${side.code}"

    fun of(book: Book): List<Starter> = FAMILIES.mapIndexed { index, (label, name) ->
        val family = book.lines.filter { name.containsMatchIn(it.name) }
        check(family.isNotEmpty()) { "The opening book has no $label" }
        val side = if (label in BLACK) Color.BLACK else Color.WHITE
        val through = mainStart(family, MAIN[label])
        val studyId = studyId(side)
        Starter(label, side, through[0].uci.take(PLIES), through[0].sans.take(PLIES)) { chapter("$studyId-$index", studyId, label, practical(through), side) }
    }

    /** The lines that go through the family's most travelled first six plies. */
    private fun mainStart(family: List<BookLine>, main: String?): List<BookLine> {
        val pinned = main?.let { m -> family.filter { "${it.sans.joinToString(" ")} ".startsWith("$m ") } }?.ifEmpty { null } ?: family
        var through = pinned.filter { it.uci.size >= PLIES }.ifEmpty { pinned }
        for (ply in 0 until PLIES) {
            val counts = through.mapNotNull { it.uci.getOrNull(ply) }.groupingBy { it }.eachCountTo(LinkedHashMap())
            val next = counts.maxByOrNull { it.value }?.key ?: break
            through = through.filter { it.uci.getOrNull(ply) == next }
        }
        return through
    }

    /** Practical positions first, then a few named alternatives of the family. */
    private fun practical(lines: List<BookLine>) = lines.sortedWith(
        compareBy<BookLine> { it.uci.size !in 12..24 }.thenBy { abs(it.uci.size - 14) }.thenComparator { a, b -> JsJson.localeCompare(fold(a.name), fold(b.name)) },
    ).take(LINES)

    /** A chapter with the book [lines], each named at its end. */
    fun chapter(id: String, studyId: String, title: String, lines: List<BookLine>, side: Color?): Chapter {
        var children = emptyList<PrepNode>()
        for (line in lines) {
            children = PrepTrees.add(children, Constants.START_FEN, line.uci)
            children = name(children, line.uci, "${line.name} (${line.eco})")
        }
        return Chapter(id, studyId, title, side, Constants.START_FEN, children, headers = linkedMapOf("Opening" to title, "Source" to "lichess-org/chess-openings CC0"))
    }

    private fun name(children: List<PrepNode>, path: List<String>, text: String): List<PrepNode> = children.map { n ->
        if (n.uci != path[0]) n else if (path.size == 1) n.copy(comment = text) else n.copy(children = name(n.children, path.drop(1), text))
    }
}
