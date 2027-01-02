package app.luna.chess.coach.luna

import app.luna.chess.coach.chess.Move
import app.luna.chess.coach.chess.Position
import app.luna.chess.coach.facts.EvidencePacket
import app.luna.chess.coach.chess.Color

/** A move named in Luna's text ([start] until [end]) and the line it starts, for the mini-board. */
data class MoveRef(
    val id: String,
    val start: Int,
    val end: Int,
    val san: String,
    val fenBefore: String,
    val line: List<String>,
    val lineSan: List<String>,
    val role: String,
)

data class ExtraLine(val fen: String, val line: List<String>, val role: String = "better")

/** Port of server/facts/move-refs.ts plus `LunaInsights.moveRefs`. Every SAN and FEN is recomputed from the board. */
object MoveRefs {
    private data class Source(val san: String, val fenBefore: String, val line: List<String>, val lineSan: List<String>, val role: String)

    private fun sources(packet: EvidencePacket, extra: List<ExtraLine>): List<Source> {
        val out = ArrayList<Source>()
        fun add(fen: String, line: List<String>, role: String) {
            try {
                var p = Position.fromStrictFen(fen)
                val steps = line.map { uci ->
                    val move = p.legalMoves().firstOrNull { it.uci == uci } ?: throw IllegalStateException("Illegal evidence line")
                    val before = p.fen()
                    p = p.play(uci)
                    move.san to before
                }
                for (i in steps.indices) {
                    out += Source(steps[i].first, steps[i].second, line.drop(i), steps.drop(i).map { it.first }, if (role == "played" && i > 0) "refutation" else role)
                }
            } catch (_: RuntimeException) { /* Incomplete or illegal evidence cannot produce a move link. */ }
        }
        val fen = packet.position.fen
        val played = packet.playedMove
        packet.lastMove?.let { last ->
            val reaches = try { Position.fromStrictFen(last.fenBefore).play(last.move.uci).fen() == fen } catch (_: RuntimeException) { false }
            if (reaches) add(last.fenBefore, listOf(last.move.uci) + packet.lines.firstOrNull()?.pvUci.orEmpty(), "played")
        }
        if (played != null) {
            add(fen, listOf(played.move.uci) + played.facts.refutation?.pvUci.orEmpty(), "played")
            add(fen, listOf(played.move.uci), "played")
            played.facts.refutation?.let { r ->
                try { add(Position.fromStrictFen(fen).play(played.move.uci).fen(), r.pvUci, "refutation") } catch (_: RuntimeException) {}
            }
        }
        for (line in packet.lines) add(fen, line.pvUci, "better")
        for (threat in listOf(packet.threats.threatBefore, packet.threats.threatAfter)) {
            val threatFen = threat.fen
            if (threat.real && !threatFen.isNullOrEmpty()) add(threatFen, threat.pvUci ?: listOfNotNull(threat.threatMove?.uci), "threat")
        }
        for (fact in packet.facts[Color.WHITE].orEmpty() + packet.facts[Color.BLACK].orEmpty()) {
            (fact.data["move"] as? Move)?.let { add(fen, listOf(it.uci), "better") }
        }
        for (item in extra) add(item.fen, item.line, item.role)
        return out
    }

    private val TOKEN = Regex("""\b(?:[KQRBN][a-h1-8]{0,2}x?[a-h][1-8](?:=[QRBN])?|[a-h]x[a-h][1-8](?:=[QRBN])?|[a-h][1-8](?:=[QRBN])?|O-O(?:-O)?)[+#]?(?![\w=+#])""")
    private val PLACE = Regex("""\b(?:on|at|from|to|square|pawn)\s+$""", RegexOption.IGNORE_CASE)
    private val MOVE_PROSE = Regex(
        """\b(?:play(?:s|ed)?|chose|recommends|replies|responds|continuation|line is|try|start with|allows|threat(?:ens)?|move|choice|Line \d+:)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val ONLY_NUMBER = Regex("""^\s*(?:\d+\.*\s*)?$""")

    /** Bare pawn SAN can also be a square in a position fact: those location mentions are not moves. */
    private fun tokens(text: String): List<MatchResult> = TOKEN.findAll(text).filter { m ->
        if (m.value.length > 2) return@filter true
        val before = text.substring(0, m.range.first)
        val sentence = before.substring(maxOf(before.lastIndexOf('.'), before.lastIndexOf('!'), before.lastIndexOf('?')) + 1)
        if (PLACE.containsMatchIn(before)) return@filter false
        sentence.isBlank() || MOVE_PROSE.containsMatchIn(sentence) || ONLY_NUMBER.containsMatchIn(sentence)
    }.toList()

    private val FIRST_CHOICE = Regex("^ is the engine.s first choice")
    private val BETTER = Regex("""\b(?:instead|better|first choice|recommends|try|start with)\b""", RegexOption.IGNORE_CASE)
    private val THREAT = Regex("""\bthreat(?:ens)?\b""", RegexOption.IGNORE_CASE)
    private val REPLY = Regex("""\b(?:reply|replies|allows|answers|responds)\b""", RegexOption.IGNORE_CASE)
    private val PLAYED = Regex("""\b(?:played|chose|your move)\b""", RegexOption.IGNORE_CASE)
    private val SCOPE = Regex("""^\s*After (\d+) (?:plies|half-moves) (?:of|in) (?:line ([1-5])|(the refutation)),""", RegexOption.IGNORE_CASE)
    private val AT_ROOT = Regex("""^\s*(?:At the start|In the root position),""", RegexOption.IGNORE_CASE)
    private val AFTER_MOVE = Regex("""^\s*After (?:your move|the played move),""", RegexOption.IGNORE_CASE)
    private val JUST_PLAYED = Regex("""\b(?:just played|last played)\s+$""", RegexOption.IGNORE_CASE)
    private val YOU_PLAYED = Regex("""\b(?:You played|You chose|Your move was)\s+$""", RegexOption.IGNORE_CASE)

    private fun build(text: String, packet: EvidencePacket, sources: List<Source>): List<MoveRef> {
        val refs = ArrayList<MoveRef>()
        val rootFen = packet.position.fen
        var previous: Source? = null
        var currentFen = rootFen
        for (token in tokens(text)) {
            val start = token.range.first
            val end = start + token.value.length
            val candidates = sources.filter { it.san == token.value }
            // JS lastIndexOf(x, -1) still looks at index 0; a move at 0 has nothing before it either way.
            val from = (start - 1).coerceAtLeast(0)
            val sentenceStart = maxOf(text.lastIndexOf('.', from), text.lastIndexOf('!', from), text.lastIndexOf('?', from)) + 1
            val sentence = text.substring(minOf(sentenceStart, start), start)
            val role = when {
                FIRST_CHOICE.containsMatchIn(text.substring(end)) || BETTER.containsMatchIn(sentence) -> "better"
                THREAT.containsMatchIn(sentence) -> "threat"
                REPLY.containsMatchIn(sentence) -> "refutation"
                PLAYED.containsMatchIn(sentence) -> "played"
                else -> null
            }
            val played = packet.playedMove
            val lastMove = packet.lastMove
            val scope = SCOPE.find(sentence)
            val scopedFen: String? = try {
                when {
                    scope != null -> {
                        val refutation = scope.groupValues[3].isNotEmpty()
                        val plies = scope.groupValues[1].toInt()
                        val line = if (refutation) played?.facts?.refutation?.pvUci else packet.lines.firstOrNull { it.rank == scope.groupValues[2].toInt() }?.pvUci
                        if (line == null || plies > line.size) continue
                        var p = Position.fromStrictFen(rootFen)
                        if (refutation && played != null) p = p.play(played.move.uci)
                        for (uci in line.take(plies)) p = p.play(uci)
                        p.fen()
                    }
                    AT_ROOT.containsMatchIn(sentence) -> rootFen
                    AFTER_MOVE.containsMatchIn(sentence) && played != null -> Position.fromStrictFen(rootFen).play(played.move.uci).fen()
                    JUST_PLAYED.containsMatchIn(sentence) && lastMove != null -> lastMove.fenBefore
                    role == "better" || YOU_PLAYED.containsMatchIn(sentence) -> rootFen
                    else -> null
                }
            } catch (_: RuntimeException) {
                continue
            }
            val frame = scopedFen ?: currentFen
            val candidate = candidates.firstOrNull { it.fenBefore == frame && (role == null || it.role == role) }
                ?: candidates.firstOrNull { it.fenBefore == frame }
                ?: when {
                    scopedFen != null -> null
                    previous?.san == token.value -> previous
                    else -> candidates.firstOrNull { it.role == role } ?: candidates.firstOrNull { it.fenBefore == rootFen } ?: candidates.firstOrNull()
                }
                ?: continue
            refs += candidate.ref("move-${refs.size + 1}", start, end)
            previous = candidate
            currentFen = Position.fromStrictFen(candidate.fenBefore).play(candidate.line[0]).fen()
        }
        return refs
    }

    private fun Source.ref(id: String, start: Int, end: Int) = MoveRef(id, start, end, san, fenBefore, line, lineSan, role)

    private val PAWN_SAN = Regex("""^[a-h][1-8](?:=[QRBN])?[+#]?$""")
    private val PAWN_TOKEN = Regex("""(?<![\w-])[a-h][1-8](?:=[QRBN])?[+#]?(?![\w=+#-])""")
    private val LOCATION = Regex("""\b(?:on|at|from|to|square|pawn|of)\s+$""", RegexOption.IGNORE_CASE)

    fun find(text: String, packet: EvidencePacket, human: HumanData?, extra: List<InsightLine> = emptyList()): List<MoveRef> {
        val fen = packet.position.fen
        val more = human?.moves.orEmpty().map { ExtraLine(fen, listOf(it.uci)) } +
            extra.filter { it.pvUci.isNotEmpty() }.map { ExtraLine(it.fen ?: fen, it.pvUci) }
        val sources = sources(packet, more)
        val refs = build(text, packet, sources).toMutableList()
        // Luna names candidate pawn moves in lists ("Qxd4 and f4 both lose"): link a bare push when it is one of this
        // position's own candidates and is not a location ("the pawn on f4").
        val roots = sources.filter { it.fenBefore == fen && PAWN_SAN.matches(it.san) }
        for (m in PAWN_TOKEN.findAll(text)) {
            val start = m.range.first
            val end = start + m.value.length
            val source = roots.firstOrNull { it.san == m.value } ?: continue
            if (refs.any { it.start < end && start < it.end } || LOCATION.containsMatchIn(text.substring(0, start))) continue
            refs += source.ref("", start, end)
        }
        return refs.sortedBy { it.start }.mapIndexed { i, r -> r.copy(id = "move-${i + 1}") }
    }
}
