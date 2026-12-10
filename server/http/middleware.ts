import { AppError, type ApiError } from "../../shared/errors";
import type { createLogger } from "../log";
import type { z } from "zod";

const BODY_LIMIT = 1024 * 1024;
export async function readJson<T>(req: Request, schema: z.ZodType<T>): Promise<T> {
  const reader = req.body?.getReader();
  let size = 0;
  let oversized = Number(req.headers.get("content-length")) > BODY_LIMIT;
  const chunks: Uint8Array[] = [];
  if (reader) {
    try {
      while (true) {
        const { value, done } = await reader.read();
        if (done) break;
        size += value.byteLength;
        // Drain without buffering: cancelling mid-upload can corrupt keep-alive framing on Bun 1.3.3.
        if (size > BODY_LIMIT) oversized = true;
        if (oversized) chunks.length = 0; else chunks.push(value);
      }
    } catch (error) {
      if (oversized) throw new AppError("payload_too_large", "Request body exceeds 1 MB");
      throw error;
    } finally { reader.releaseLock(); }
  }
  if (oversized) throw new AppError("payload_too_large", "Request body exceeds 1 MB");
  const bytes = new Uint8Array(size);
  let offset = 0;
  for (const chunk of chunks) { bytes.set(chunk, offset); offset += chunk.byteLength; }
  let body: unknown;
  try { body = JSON.parse(new TextDecoder("utf-8", { fatal: true }).decode(bytes)); }
  catch { throw new AppError("bad_request", "Request body must be UTF-8 JSON"); }
  const result = schema.safeParse(body);
  if (!result.success) throw new AppError("bad_request", "Request validation failed", { fields: result.error.flatten() });
  return result.data;
}

export function withRequestLog(handler: (req: Request) => Response | Promise<Response>, log: ReturnType<typeof createLogger>) {
  return async (req: Request): Promise<Response> => {
    const requestId = crypto.randomUUID();
    const start = performance.now();
    let response: Response;
    try { response = await handler(req); }
    catch (error) {
      log.error("Request failed", { requestId, error: String(error) });
      const body: ApiError = { error: {
        code: error instanceof AppError ? error.code : "internal",
        message: error instanceof AppError ? error.message : "Internal server error",
        details: error instanceof AppError ? error.details : {},
      } };
      const status = error instanceof AppError ? ({ bad_request: 400, payload_too_large: 413, invalid_pgn: 422, upstream_error: 502, invalid_fen: 422, illegal_move: 422, not_found: 404, engine_unavailable: 503, engine_crashed: 502, engine_timeout: 504, aborted: 499, internal: 500 } as const)[error.code] : 500;
      response = Response.json(body, { status });
    }
    response.headers.set("X-Request-Id", requestId);
    log.info("HTTP request", { requestId, method: req.method, path: new URL(req.url).pathname, status: response.status, durationMs: Math.round(performance.now() - start) });
    return response;
  };
}
