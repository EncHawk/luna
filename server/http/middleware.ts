import { AppError, type ApiError } from "../../shared/errors";
import type { createLogger } from "../log";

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
        message: "Internal server error", details: {},
      } };
      response = Response.json(body, { status: 500 });
    }
    response.headers.set("X-Request-Id", requestId);
    log.info("HTTP request", { requestId, method: req.method, path: new URL(req.url).pathname, status: response.status, durationMs: Math.round(performance.now() - start) });
    return response;
  };
}
