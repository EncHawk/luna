package app.luna.chess.coach

/**
 * Port of shared/errors.ts. [code] uses the desktop error codes (`invalid_fen`, `illegal_move`, ...);
 * [details] keeps the desktop detail keys. [kind] is the desktop error class name, used by parity tests.
 */
open class LunaError(
    val code: String,
    message: String,
    val details: Map<String, Any?> = emptyMap(),
) : RuntimeException(message) {
    open val kind: String get() = "AppError"
}

/** Port of FenError: code `invalid_fen` with `details.reason` set to one of the desktop reasons. */
class FenError(
    val reason: String,
    message: String,
    details: Map<String, Any?> = emptyMap(),
) : LunaError("invalid_fen", message, details + ("reason" to reason)) {
    override val kind: String get() = "FenError"
}
