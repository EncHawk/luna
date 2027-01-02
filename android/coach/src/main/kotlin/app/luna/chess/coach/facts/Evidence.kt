package app.luna.chess.coach.facts

import app.luna.chess.coach.WinProb
import app.luna.chess.coach.analysis.AnalysisResult
import app.luna.chess.coach.analysis.ProbeResult
import app.luna.chess.coach.analysis.Probes
import app.luna.chess.coach.analysis.Score
import app.luna.chess.coach.chess.Color
import app.luna.chess.coach.chess.Move
import app.luna.chess.coach.chess.MoveFlag
import app.luna.chess.coach.chess.Position
import app.luna.chess.coach.chess.See
import app.luna.chess.coach.chess.materialAlongPv
import app.luna.chess.coach.facts.FactCommon.data
import app.luna.chess.coach.facts.FactCommon.sideName
import app.luna.chess.coach.json.JsJson
import app.luna.chess.coach.json.JsonEncodable

// --- Packet types (shared/schemas.ts evidencePacketSchema; Maia's `humanlike` is not part of the Android port) ---------

data class PacketPosition(val fen: String, val turn: Color, val moveNumber: Long, val phase: String, val pieces: Map<Color, List<String>>) : JsonEncodable {
    override fun toJson(): Map<String, Any?> = linkedMapOf("fen" to fen, "turn" to turn, "moveNumber" to moveNumber, "phase" to phase, "pieces" to pieces)
}

data class PacketLine(val rank: Int, val move: Move, val score: Score, val pvSan: List<String>, val pvUci: List<String>, val materialAlongPv: List<Int>) : JsonEncodable {
    override fun toJson(): Map<String, Any?> =
        linkedMapOf("rank" to rank, "move" to move, "score" to score, "pvSan" to pvSan, "pvUci" to pvUci, "materialAlongPv" to materialAlongPv)
}

data class Refutation(val move: Move, val pvSan: List<String>, val pvUci: List<String>) : JsonEncodable {
    override fun toJson(): Map<String, Any?> = linkedMapOf("move" to move, "pvSan" to pvSan, "pvUci" to pvUci)
}

data class MoveFacts(
    val flags: List<String>,
    val captured: String?,
    val seeAtDestination: Int,
    val leavesHanging: List<String>,
    val defends: List<String>,
    val discoversAttack: List<Fact>,
    val parriesThreat: Boolean,
    val createsThreat: ProbeResult?,
    val refutation: Refutation?,
    val materialAlongPv: List<Int>,
) : JsonEncodable {
    override fun toJson(): Map<String, Any?> = linkedMapOf<String, Any?>("flags" to flags).apply {
        if (captured != null) put("captured", captured)
        put("seeAtDestination", seeAtDestination); put("leavesHanging", leavesHanging); put("defends", defends)
        put("discoversAttack", discoversAttack); put("parriesThreat", parriesThreat); put("createsThreat", createsThreat)
        put("refutation", refutation); put("materialAlongPv", materialAlongPv)
    }
}

/** [rank] is the played move's MultiPV rank, or null when it was outside the [linesConsidered] analysed lines. */
data class PlayedMove(
    val move: Move,
    val rank: Int?,
    val linesConsidered: Int,
    val winBefore: Double,
    val winAfter: Double,
    val loss: Double,
    val classification: String,
    val refutationPv: List<String>,
    val facts: MoveFacts,
) : JsonEncodable {
    /** The desktop's `rank`: a number, or "outside top N". */
    val rankLabel: Any get() = rank ?: "outside top $linesConsidered"

    override fun toJson(): Map<String, Any?> = linkedMapOf(
        "move" to move, "rank" to rankLabel, "winBefore" to winBefore, "winAfter" to winAfter, "loss" to loss,
        "classification" to classification, "refutationPv" to refutationPv, "facts" to facts,
    )
}

data class PacketMeta(val engine: String, val depth: Int, val multipv: Int, val evidenceVersion: String = EVIDENCE_VERSION) : JsonEncodable {
    override fun toJson(): Map<String, Any?> =
        linkedMapOf("evidenceVersion" to evidenceVersion, "engine" to engine, "depth" to depth, "multipv" to multipv, "generatedAt" to null)

    companion object {
        const val EVIDENCE_VERSION = "evidence.v1"
    }
}

data class PacketLastMove(val fenBefore: String, val move: Move) : JsonEncodable {
    override fun toJson(): Map<String, Any?> = linkedMapOf("fenBefore" to fenBefore, "move" to move)
}

data class EvidencePacket(
    val position: PacketPosition,
    val eval: Score?,
    val lines: List<PacketLine>,
    val facts: Map<Color, List<Fact>>,
    val threats: Probes,
    val meta: PacketMeta,
    val playedMove: PlayedMove? = null,
    /** The move that led to [position], when the caller knows it (the desktop adds it after building the packet). */
    val lastMove: PacketLastMove? = null,
) : JsonEncodable {
    override fun toJson(): Map<String, Any?> = linkedMapOf<String, Any?>(
        "position" to position, "eval" to eval, "lines" to lines,
    ).apply {
        if (playedMove != null) put("playedMove", playedMove)
        put("facts", facts); put("threats", threats); put("meta", meta)
        if (lastMove != null) put("lastMove", lastMove)
    }
}

// --- server/facts/index.ts -------------------------------------------------------------------------------------------

object Evidence {
    /** Plies kept of each engine line and refutation (desktop `slice(0, 12)`; probes keep 8). */
    const val PV_PLIES = 12

    /** Every raw fact about [position], plus `only_move` when the top two [analysis] lines are 15+ points apart. */
    fun computeFacts(position: Position, analysis: AnalysisResult? = null, probes: Probes? = null): List<Fact> {
        val material = position.material()
        val result = ArrayList<Fact>()
        result += hangingFacts(position)
        result += lineFacts(position)
        result += moveTactics(position)
        result += trappedFacts(position)
        result += kingSafetyFacts(position)
        result += structureFacts(position)
        result += threatFacts(probes)
        for (side in listOf(Color.WHITE, Color.BLACK)) {
            val balance = material.balance * (if (side == Color.WHITE) 1 else -1)
            val counts = material.counts.getValue(side)
            val theirs = material.counts.getValue(side.opposite)
            fun c(m: Map<String, Int>, t: String) = m.getValue(t)
            val imbalance = ArrayList<String>()
            if (c(counts, "b") >= 2 && c(theirs, "b") < 2) imbalance += "bishop pair"
            if (c(counts, "r") > c(theirs, "r") && c(counts, "r") - c(theirs, "r") == c(theirs, "b") + c(theirs, "n") - c(counts, "b") - c(counts, "n")) imbalance += "exchange up"
            if (c(counts, "p") > c(theirs, "p")) imbalance += "${c(counts, "p") - c(theirs, "p")} extra pawn(s)"
            result += Fact(
                type = "material", side = side, squares = emptyList(), pieces = emptyList(), salience = 30,
                data = data("balance" to balance, "imbalance" to imbalance),
                text = "${sideName(side)} material balance is $balance pawns" + (if (imbalance.isNotEmpty()) " (${imbalance.joinToString(", ")})" else "") + ".",
            )
        }
        val lines = analysis?.lines.orEmpty()
        if (lines.size >= 2) {
            val (best, second) = lines
            val gap = WinProb.forSide(best.score, position.turn).winPct - WinProb.forSide(second.score, position.turn).winPct
            if (gap >= 15) {
                result += Fact(
                    type = "only_move", side = position.turn, squares = listOf(best.move.from, best.move.to), pieces = emptyList(), salience = 65,
                    data = data("best" to best.move, "secondBest" to second.move, "gap" to gap),
                    text = "${best.move.san} beats ${second.move.san} by ${JsJson.number(gap)} win-percentage points.",
                )
            }
        }
        return result
    }

    /**
     * Dedupes facts by (type, side, data) — a later duplicate replaces the earlier one in its slot, as a JS `Map`
     * does — then orders by salience, type, side and data JSON (JS `localeCompare`) and keeps the first [limit].
     */
    fun rankFacts(facts: List<Fact>, limit: Int = 12): List<Fact> {
        val unique = LinkedHashMap<String, Fact>()
        for (f in facts) unique[JsJson.stringify(listOf(f.type, f.side.code, f.data))] = f
        val dataJson = java.util.IdentityHashMap<Fact, String>()
        fun json(f: Fact) = dataJson.getOrPut(f) { JsJson.stringify(f.data) }
        return unique.values.sortedWith { a, b ->
            when {
                a.salience != b.salience -> b.salience - a.salience
                else -> JsJson.localeCompare(a.type, b.type).takeIf { it != 0 }
                    ?: JsJson.localeCompare(a.side.code, b.side.code).takeIf { it != 0 }
                    ?: JsJson.localeCompare(json(a), json(b))
            }
        }.take(limit)
    }

    /** What the played [move] does: hanging pieces it leaves, threats it parries or creates, and the refutation. */
    fun computeMoveFacts(position: Position, move: Move, probes: Probes? = null, afterAnalysis: AnalysisResult? = null, loss: Double = 0.0): MoveFacts {
        val after = position.play(move.uci)
        val before = hangingFacts(position).filter { it.side == position.turn }.map { it.squares[0] }
        val next = hangingFacts(after).filter { it.side == position.turn }.map { it.squares[0] }
        val threat = probes?.threatBefore
        val reply = afterAnalysis?.lines?.firstOrNull()
        val threatMove = threat?.threatMove
        val threatReply = threatMove?.let { tm -> after.legalMoves().firstOrNull { it.uci == tm.uci } }
        val parriesThreat = threat != null && threat.real && threatMove != null && (
            threatReply == null ||
                (MoveFlag.CAPTURE in threatMove.flags || MoveFlag.MATE in threatMove.flags) && MoveFlag.MATE !in threatReply.flags &&
                (MoveFlag.CAPTURE !in threatReply.flags || after.see(threatReply) <= 0)
            )
        val afterPieces = after.pieces()
        val defends = position.pieces()
            .filter { it.color == position.turn && position.attackers(it.square, after.turn).isNotEmpty() }
            .map { if (it.square == move.from) move.to else it.square }
            .filter { sq -> afterPieces.any { it.square == sq && it.color == position.turn } && See.captureGains(afterPieces, sq).none { it.gain > 0 } }
        return MoveFacts(
            flags = move.flags,
            captured = move.captured,
            seeAtDestination = -maxOf(0, See.captureGains(afterPieces, move.to).maxOfOrNull { it.gain } ?: 0),
            leavesHanging = next.filter { sq -> (if (sq == move.to) move.from else sq) !in before },
            defends = defends,
            discoversAttack = discoveredByMove(position, move),
            parriesThreat = parriesThreat,
            createsThreat = probes?.threatAfter?.takeIf { it.real },
            refutation = if (loss >= 5 && reply != null) Refutation(reply.move, reply.pvSan.take(PV_PLIES), reply.pvUci.take(PV_PLIES)) else null,
            materialAlongPv = if (reply != null) materialAlongPv(after, reply.pvUci.take(PV_PLIES)) else emptyList(),
        )
    }

    /**
     * The evidence packet the narrator sees: ranked facts per side (ids f1.. across White then Black), up to five
     * engine lines and, for a played move, its loss, classification and move facts.
     */
    fun buildEvidencePacket(
        position: Position,
        analysis: AnalysisResult,
        playedMove: String? = null,
        probes: Probes? = null,
        afterAnalysis: AnalysisResult? = null,
    ): EvidencePacket {
        if (analysis.fen != position.fen()) throw CoachException("Analysis does not match evidence position")
        val raw = computeFacts(position, analysis, probes)
        var id = 0
        val facts = linkedMapOf<Color, List<Fact>>()
        for (side in listOf(Color.WHITE, Color.BLACK)) facts[side] = rankFacts(raw.filter { it.side == side }).map { it.copy(id = "f${++id}") }
        val lines = analysis.lines.take(5).map { line ->
            PacketLine(line.rank, line.move, line.score, line.pvSan.take(PV_PLIES), line.pvUci.take(PV_PLIES), materialAlongPv(position, line.pvUci.take(PV_PLIES)))
        }
        var played: PlayedMove? = null
        if (!playedMove.isNullOrEmpty()) {
            val move = position.legalMoves().firstOrNull { it.uci == playedMove }
            val after = position.play(playedMove)
            if (afterAnalysis == null || afterAnalysis.fen != after.fen() || analysis.score == null || afterAnalysis.score == null) {
                throw CoachException("Played evidence requires matching after analysis and scores")
            }
            val winBefore = WinProb.forSide(analysis.score, position.turn).winPct
            val winAfter = WinProb.forSide(afterAnalysis.score, position.turn).winPct
            val loss = maxOf(0.0, winBefore - winAfter)
            val rank = analysis.lines.firstOrNull { it.move.uci == playedMove }?.rank
            val moveFacts = computeMoveFacts(position, move!!, probes, afterAnalysis, loss).let { mf ->
                mf.copy(discoversAttack = mf.discoversAttack.map { it.copy(id = "f${++id}") })
            }
            played = PlayedMove(
                move = move, rank = rank, linesConsidered = analysis.lines.size, winBefore = winBefore, winAfter = winAfter, loss = loss,
                classification = Classify.classifyMove(loss, rank == 1, raw.any { it.type == "only_move" }),
                refutationPv = moveFacts.refutation?.pvSan ?: emptyList(), facts = moveFacts,
            )
        }
        return EvidencePacket(
            position = PacketPosition(position.fen(), position.turn, position.fullmoves, phase(position), renderPieceList(position)),
            eval = analysis.score,
            lines = lines,
            facts = facts,
            threats = probes ?: Probes.none(),
            meta = PacketMeta(analysis.engine, analysis.depth, analysis.multipv),
            playedMove = played,
        )
    }
}
