import { gameRoutes } from "./game-routes";
import { deckRoutes } from "./deck-routes";
import type { ReviewJobs } from "../review/job";
import { evidence } from "./handlers/evidence";
import type { Config } from "../config";
import type { EnginePool } from "../engine/pool";
import type { Analyzer } from "../engine/analyze";
import { analyze, analysisStream } from "./handlers/analyze";
import type { Database } from "bun:sqlite";
import { health } from "./handlers/health";
import { withRequestLog } from "./middleware";
import type { createLogger } from "../log";
import { position, importFen } from "./handlers/position";

export function createRoutes(config: Config, engine: EnginePool, db: Database | null, log: ReturnType<typeof createLogger>, analyzer: Analyzer, startupError?: string, reviewJobs?: ReviewJobs | null) {
  // Keep method errors inside the API's JSON and request-log contract.
  const route = (method: string, handler: (req: Request) => Response | Promise<Response>) => withRequestLog(req =>
    method.split(", ").includes(req.method) ? handler(req) : Response.json({ error: { code: "bad_request", message: "Method not allowed", details: {} } }, { status: 405, headers: { Allow: method } }), log);
  return {
    ...gameRoutes(db, reviewJobs, route),
    ...deckRoutes(db, reviewJobs, analyzer, route),
    "/api/health": route("GET", () => health(config, engine, db, startupError)),
    "/api/evidence": route("POST", req => evidence(req, analyzer)),
    "/api/analyze": route("POST", req => analyze(req, analyzer)),
    "/api/analyze/stream": route("GET", req => analysisStream(req, analyzer)),
    "/api/position": route("POST", position),
    "/api/import/fen": route("POST", importFen),
  };
}
