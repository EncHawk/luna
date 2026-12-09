import type { Config } from "../config";
import type { UciProcess } from "../engine/uci-process";
import type { Database } from "bun:sqlite";
import { health } from "./handlers/health";
import { withRequestLog } from "./middleware";
import type { createLogger } from "../log";
import { position, importFen } from "./handlers/position";

export function createRoutes(config: Config, engine: UciProcess, db: Database | null, log: ReturnType<typeof createLogger>, startupError?: string) {
  return {
    "/api/health": { GET: withRequestLog(() => health(config, engine, db, startupError), log) },
    "/api/position": { POST: withRequestLog(position, log) },
    "/api/import/fen": { POST: withRequestLog(importFen, log) },
  };
}
