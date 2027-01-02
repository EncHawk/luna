package app.luna.chess.coach.parity

import app.luna.chess.coach.LunaError
import app.luna.chess.coach.chess.CaptureGain
import app.luna.chess.coach.chess.Color
import app.luna.chess.coach.chess.FenWarning
import app.luna.chess.coach.chess.Material
import app.luna.chess.coach.chess.Move
import app.luna.chess.coach.chess.PositionView
import app.luna.chess.coach.chess.SeeException
import app.luna.chess.coach.chess.Status
import app.luna.chess.coach.chess.ViewStatus
import app.luna.chess.coach.pgn.ParsedGame
import app.luna.chess.coach.pgn.Pgn
import app.luna.chess.coach.pgn.PgnSetupException
import app.luna.chess.coach.pgn.PgnTree
import app.luna.chess.coach.tree.HistoryEntry
import app.luna.chess.coach.tree.MoveNode
import app.luna.chess.coach.tree.MoveTree

/** Converts Kotlin results to the JSON shapes the desktop export wrote. */
object Shapes {
    fun move(m: Move): Map<String, Any?> = buildMap {
        put("uci", m.uci); put("san", m.san); put("from", m.from); put("to", m.to); put("flags", m.flags)
        if (m.captured != null) put("captured", m.captured)
        if (m.promotion != null) put("promotion", m.promotion)
    }

    fun status(s: Status) = mapOf("check" to s.check, "checkmate" to s.checkmate, "stalemate" to s.stalemate,
        "insufficientMaterial" to s.insufficientMaterial, "fiftyMoveRule" to s.fiftyMoveRule)

    fun viewStatus(s: ViewStatus) = mapOf("check" to s.check, "checkmate" to s.checkmate, "stalemate" to s.stalemate,
        "insufficientMaterial" to s.insufficientMaterial, "fiftyMove" to s.fiftyMove)

    fun material(m: Material) = mapOf("white" to m.white, "black" to m.black, "balance" to m.balance,
        "counts" to mapOf("w" to m.counts.getValue(Color.WHITE), "b" to m.counts.getValue(Color.BLACK)))

    /** The view without legalMoves (the fixture omits them; they equal legalMoves()). */
    fun viewWithoutMoves(v: PositionView) = mapOf(
        "fen" to v.fen, "turn" to v.turn.code, "moveNumber" to v.moveNumber, "board" to v.board,
        "pieces" to v.pieces.map { mapOf("sq" to it.sq, "type" to it.type, "color" to it.color.code) },
        "status" to viewStatus(v.status),
        "material" to mapOf("white" to v.material.white, "black" to v.material.black, "balance" to v.material.balance),
    )

    fun warnings(list: List<FenWarning>) = list.map { mapOf("code" to it.code, "message" to it.message) }

    fun gains(list: List<CaptureGain>) = list.map { mapOf("from" to it.from, "gain" to it.gain) }

    fun error(e: Throwable): Map<String, Any?> = when (e) {
        is LunaError -> mapOf("name" to e.kind, "code" to e.code, "message" to e.message, "details" to e.details)
        is SeeException, is PgnSetupException -> mapOf("name" to "Error", "message" to e.message)
        else -> throw e
    }

    /** The export's `attempt()`: `{result}` or `{error}`. */
    fun attempt(block: () -> Any?): Map<String, Any?> = try {
        mapOf("result" to block())
    } catch (e: LunaError) {
        mapOf("error" to error(e))
    } catch (e: SeeException) {
        mapOf("error" to error(e))
    } catch (e: PgnSetupException) {
        mapOf("error" to error(e))
    }

    fun game(g: ParsedGame): Map<String, Any?> = mapOf(
        "initialFen" to g.initialFen,
        "plies" to g.plies.map { mapOf("ply" to it.ply, "uci" to it.uci, "san" to it.san, "fenBefore" to it.fenBefore, "fenAfter" to it.fenAfter) },
        "headers" to g.headers, "white" to g.white, "black" to g.black, "result" to g.result,
        "warnings" to g.warnings, "pgn" to g.pgn, "dedupeKey" to Pgn.dedupeKey(g),
    )

    fun node(n: MoveNode): Map<String, Any?> = buildMap {
        put("id", n.id); put("uci", n.uci); put("san", n.san); put("fen", n.fen)
        if (n.comment != null) put("comment", n.comment)
        if (n.nags != null) put("nags", n.nags)
        put("children", n.children.map(::node))
    }

    fun tree(t: MoveTree): Map<String, Any?> = mapOf("children" to t.children.map(::node))

    fun pgnTree(t: PgnTree): Map<String, Any?> =
        mapOf("initialFen" to t.initialFen, "headers" to t.headers, "children" to t.children.map(::node), "warnings" to t.warnings)

    fun entry(e: HistoryEntry): Map<String, Any?> = mapOf("uci" to e.uci, "san" to e.san, "fen" to e.fen)

    // --- JSON fixture -> Kotlin ---------------------------------------------------------------------------------

    fun toNode(v: Any?): MoveNode {
        val m = Fixtures.obj(v)
        return MoveNode(
            id = m["id"] as String, uci = m["uci"] as String, san = m["san"] as String, fen = m["fen"] as String,
            comment = m["comment"] as String?,
            nags = (m["nags"] as List<*>?)?.map { (it as Double).toInt() },
            children = Fixtures.list(m["children"]).map(::toNode),
        )
    }

    fun toTree(v: Any?): MoveTree = MoveTree(Fixtures.list(Fixtures.obj(v)["children"]).map(::toNode))

    fun toEntries(v: Any?): List<HistoryEntry> = Fixtures.list(v).map {
        val m = Fixtures.obj(it)
        HistoryEntry(m["uci"] as String, m["san"] as String, m["fen"] as String)
    }

    fun toPath(v: Any?): List<String> = Fixtures.list(v).map { it as String }

    @Suppress("UNCHECKED_CAST")
    fun toHeaders(v: Any?): Map<String, String> = v as Map<String, String>
}
