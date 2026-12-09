export type ErrorCode = "engine_unavailable" | "engine_crashed" | "engine_timeout" | "invalid_fen" | "aborted" | "bad_request" | "not_found" | "internal";
export interface ApiError {
  error: { code: ErrorCode; message: string; details: Record<string, unknown> };
}
export class AppError extends Error {
  constructor(public readonly code: ErrorCode, message: string) {
    super(message);
    this.name = "AppError";
  }
}
