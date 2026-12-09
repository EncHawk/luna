import type { Config } from "../config";
import type { UciProcess } from "../engine/uci-process";
import type { Database } from "bun:sqlite";
import { health } from "./handlers/health";
import { withRequestLog } from "./middleware";
import type { createLogger } from "../log";
import { position, importFen } from "./handlers/position";

export function createRoutes(config: Config, engine: UciProcess, db: Database | null, log: ReturnType<typeof createLogger>, startupError?: string) {
  // Keep method errors inside the API's JSON and request-log contract.
  const route = (method: string, handler: (req: Request) => Response | Promise<Response>) => withRequestLog(req =>
    req.method === method ? handler(req) : Response.json({ error: { code: "bad_request", message: "Method not allowed", details: {} } }, { status: 405, headers: { Allow: method } }), log);
  return {
    "/api/health": route("GET", () => health(config, engine, db, startupError)),
    "/api/position": route("POST", position),
    "/api/import/fen": route("POST", importFen),
  };
}
