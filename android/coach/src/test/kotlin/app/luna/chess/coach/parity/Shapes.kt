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
        is SeeException -> mapOf("name" to "Error", "message" to e.message)
        else -> throw e
    }

    /** The export's `attempt()`: `{result}` or `{error}`. */
    fun attempt(block: () -> Any?): Map<String, Any?> = try {
        mapOf("result" to block())
    } catch (e: LunaError) {
        mapOf("error" to error(e))
    } catch (e: SeeException) {
        mapOf("error" to error(e))
    }
}
