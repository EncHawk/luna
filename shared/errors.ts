export type ErrorCode = "engine_unavailable" | "engine_crashed" | "engine_timeout" | "invalid_pgn" | "upstream_error" | "invalid_fen" | "illegal_move" | "payload_too_large" | "aborted" | "bad_request" | "not_found" | "internal";
export interface ApiError {
  error: { code: ErrorCode; message: string; details: Record<string, unknown> };
}
export class AppError extends Error {
  constructor(public readonly code: ErrorCode, message: string, public readonly details: Record<string, unknown> = {}) {
    super(message);
    this.name = "AppError";
  }
}
export type FenErrorReason = "field_count" | "rank_count" | "rank_width" | "bad_piece" | "kings" | "pawns_on_backrank" | "too_many_pawns" | "too_many_pieces" | "impossible_material" | "opposite_check" | "impossible_check" | "bad_turn" | "bad_counter" | "bad_castling" | "bad_en_passant";
export class FenError extends AppError {
  constructor(reason: FenErrorReason, message: string, details: Record<string, unknown> = {}) {
    super("invalid_fen", message, { ...details, reason });
    this.name = "FenError";
  }
}
