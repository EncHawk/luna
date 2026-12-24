import { AppError } from "../../shared/errors";
import { PrepAnalysis } from "../engine/prep";
import { prepRepository } from "../db/repos/opening-prep";
import { prepRoutes } from "./prep-routes";
import { openingRoutes } from "./opening-routes";
import { SettingsService } from "../settings";
import { modelRoutes } from "./model-routes";
import { settings } from "./handlers/settings";
import { socraticRoutes } from "./socratic-routes";
import type { Maia } from "../engine/maia";
import { humanlike } from "./handlers/humanlike";
import { gameRoutes } from "./game-routes";
import { deckRoutes } from "./deck-routes";
import type { ReviewJobs } from "../review/job";
import { explain } from "./handlers/explain";
import type { Narrator } from "../narrator/explain";
import { evidence } from "./handlers/evidence";
import { luna } from "./handlers/luna";
import type { LunaInsights } from "../insights/luna";
import { installedOllama } from "../narrator/ollama";
import type { Config } from "../config";
import type { EnginePool } from "../engine/pool";
import type { Analyzer } from "../engine/analyze";
import { analyze, analysisStream } from "./handlers/analyze";
import type { Database } from "bun:sqlite";
import { health } from "./handlers/health";
import { withRequestLog } from "./middleware";
import type { createLogger } from "../log";
import { position, importFen } from "./handlers/position";
import { opening, pgnTree, openingsPath } from "./handlers/pgn-tree";

export function createRoutes(config: Config, engine: EnginePool, db: Database | null, log: ReturnType<typeof createLogger>, analyzer: Analyzer, startupError?: string, reviewJobs?: ReviewJobs | null, narrator?: Narrator, maia?: Maia, preferences = new SettingsService(db, config), insights?: LunaInsights) {
  // Keep method errors inside the API's JSON and request-log contract.
  const route = (method: string, handler: (req: Request) => Response | Promise<Response>) => withRequestLog(req =>
    method.split(", ").includes(req.method) ? handler(req) : Response.json({ error: { code: "bad_request", message: "Method not allowed", details: {} } }, { status: 405, headers: { Allow: method } }), log);
  const prepEngine = db ? new PrepAnalysis(analyzer, prepRepository(db)) : null;
  return {
    ...prepRoutes(db, route, () => openingsPath(config.DB_PATH), analyzer, prepEngine ?? undefined),
    ...openingRoutes(db, config.DB_PATH, analyzer, route, () => preferences.get(), prepEngine),
    ...modelRoutes(preferences, route, narrator),
    "/api/settings": route("GET, PUT", req => settings(req, preferences)),
    "/api/settings/models": route("GET", async () => Response.json(await preferences.models())),
    ...gameRoutes(db, reviewJobs, route, narrator, () => preferences.get().reviewDepth, () => preferences.get().defaultLevel),
    ...deckRoutes(db, reviewJobs, analyzer, route),
    ...socraticRoutes(db, reviewJobs, analyzer, narrator, route, () => preferences.get().defaultLevel),
    "/api/narration/gaps": route("GET", () => narrator?.exportGaps() ?? new Response("", { headers: { "Content-Type": "application/x-ndjson" } })),
    "/api/explain": route("POST", req => { if (!narrator) throw new Error("Narrator unavailable"); return explain(req, analyzer, narrator, maia, preferences.get()); }),
    "/api/health": route("GET", async () => {
      const model = insights ? await installedOllama(undefined, config.LUNA_MODEL) : null;
      return health(config, engine, db, startupError, narrator?.runtime, maia, model ? { available: model.available, model: model.model } : undefined);
    }),
    "/api/humanlike": route("GET", req => humanlike(req, maia, preferences.get().humanRating)),
    "/api/evidence": route("POST", req => evidence(req, analyzer)),
    "/api/luna": route("POST", req => { if (!insights) throw new AppError("engine_unavailable", "Luna is not configured"); return luna(req, analyzer, insights, maia, { depth: config.DEFAULT_DEPTH, humanRating: preferences.get().humanRating }); }),
    "/api/analyze": route("POST", req => analyze(req, analyzer)),
    "/api/analyze/stream": route("GET", req => analysisStream(req, analyzer)),
    "/api/position": route("POST", position),
    "/api/import/fen": route("POST", importFen),
    "/api/pgn/tree": route("POST", pgnTree),
    "/api/opening": route("POST", req => opening(req, config.DB_PATH)),
  };
}
