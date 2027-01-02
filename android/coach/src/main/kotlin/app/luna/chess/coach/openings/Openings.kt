package app.luna.chess.coach.openings

import app.luna.chess.coach.Constants
import app.luna.chess.coach.chess.JsText
import app.luna.chess.coach.chess.Position
import app.luna.chess.coach.prep.Book
import java.io.File

data class Opening(val eco: String, val name: String)

data class OpeningHit(val eco: String, val name: String, val ply: Int)

/**
 * Port of server/chess/openings.ts: opening names keyed by the first four FEN fields, read from the CC0
 * chess-openings TSV (`eco<TAB>name<TAB>pgn`). The app loads the precomputed [BUNDLED_RESOURCE] table instead of
 * replaying every line at startup; [OpeningsTableGenerator] builds it from `vendor/chess-openings/openings.tsv`.
 */
object Openings {
    const val BUNDLED_RESOURCE = "/app/luna/chess/coach/openings/openings-table.tsv"
    private const val TABLE_HEADER = "key\teco\tname"

    fun key(fen: String): String = fen.split(" ").take(4).joinToString(" ")

    private val TRAILING = Regex("[+#!?]+$")
    private val MOVE_NUMBER = Regex("^\\d+\\.+")
    private val LINE_BREAK = Regex("\\r?\\n")
    private val SPACES = Regex("[${app.luna.chess.coach.pgn.JsRe.WS}]+")

    private fun plain(san: String) = san.replace(TRAILING, "")

    /** Replays each row's SAN line from the start position; the first row reaching a position names it. */
    fun parseOpenings(tsv: String): LinkedHashMap<String, Opening> {
        val table = LinkedHashMap<String, Opening>()
        val lines = tsv.split(LINE_BREAK)
        val columns = lines[0].split("\t").map { JsText.trim(it).lowercase() }
        val eco = columns.indexOf("eco")
        val name = columns.indexOf("name")
        val pgn = columns.indexOf("pgn")
        if (eco < 0 || name < 0 || pgn < 0) return table
        for (row in lines.drop(1)) {
            val fields = row.split("\t")
            val line = fields.getOrNull(pgn)
            if (line.isNullOrEmpty()) continue
            var position = Position.fromStrictFen(Constants.START_FEN)
            var ok = true
            for (token in line.split(SPACES)) {
                val san = token.replace(MOVE_NUMBER, "") // "1.", "1.e4" and "1...e5" all lose their move number
                if (san.isEmpty()) continue
                val move = position.legalMoves().firstOrNull { plain(it.san) == plain(san) }
                if (move == null) { ok = false; break }
                position = position.play(move.uci)
            }
            // The first entry for a position wins, matching the dataset's ECO ordering.
            val k = key(position.fen())
            if (ok && !table.containsKey(k)) {
                table[k] = Opening(JsText.trim(fields.getOrElse(eco) { "" }), JsText.trim(fields.getOrElse(name) { "" }))
            }
        }
        return table
    }

    /** The deepest named position along a line of FENs (index = plies from the line's start). */
    fun deepestOpening(table: Map<String, Opening>, fens: List<String>): OpeningHit? {
        for (ply in fens.indices.reversed()) {
            val hit = table[key(fens[ply])]
            if (hit != null) return OpeningHit(hit.eco, hit.name, ply)
        }
        return null
    }

    /** Serialises a table in the compact bundled format: a `key eco name` header, then one tab-separated row per entry. */
    fun writeTable(table: Map<String, Opening>): String = buildString {
        append(TABLE_HEADER).append('\n')
        for ((k, v) in table) append(k).append('\t').append(v.eco).append('\t').append(v.name).append('\n')
    }

    fun readTable(text: String): LinkedHashMap<String, Opening> {
        val table = LinkedHashMap<String, Opening>()
        val lines = text.split('\n')
        require(lines.firstOrNull() == TABLE_HEADER) { "Not an openings table" }
        for (line in lines.drop(1)) {
            if (line.isEmpty()) continue
            val (k, eco, name) = line.split('\t', limit = 3)
            table[k] = Opening(eco, name)
        }
        return table
    }

    private val bundled: Map<String, Opening>? by lazy {
        Openings::class.java.getResourceAsStream(BUNDLED_RESOURCE)?.use { readTable(it.readBytes().toString(Charsets.UTF_8)) }
    }

    /** The precomputed table shipped in this module, or null if the resource is missing (lookups report unavailable). */
    fun bundledTable(): Map<String, Opening>? = bundled
}

/** Build step: `./gradlew :coach:generateOpeningsTable` replays the vendored TSV and writes the bundled table, and [Book] beside it. */
object OpeningsTableGenerator {
    @JvmStatic
    fun main(args: Array<String>) {
        require(args.size == 2) { "usage: OpeningsTableGenerator <openings.tsv> <openings-table.tsv>" }
        val tsv = File(args[0]).readText(Charsets.UTF_8)
        val table = Openings.parseOpenings(tsv)
        val out = File(args[1])
        out.parentFile.mkdirs()
        out.writeText(Openings.writeTable(table), Charsets.UTF_8)
        println("openings table: ${table.size} positions -> ${out.path}")
        val book = Book.parse(tsv)
        out.resolveSibling(Book.BUNDLED_RESOURCE.substringAfterLast('/')).writeText(book.write(), Charsets.UTF_8)
        println("opening book: ${book.lines.size} lines, ${book.positions} positions")
    }
}
