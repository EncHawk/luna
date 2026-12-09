import type { Database } from "bun:sqlite";
import type { Health } from "../../../shared/types";
import type { Config } from "../../config";
import { databaseHealthy } from "../../db";
import type { UciProcess } from "../../engine/uci-process";

export function health(config: Config, engine: UciProcess, db: Database | null, startupError?: string): Response {
  const engineReady = engine.state === "idle" || engine.state === "searching" || engine.state === "stopping";
  const dbOk = databaseHealthy(db);
  const body: Health = {
    ok: engineReady && dbOk,
    engine: {
      name: engine.name, version: engine.version,
      poolSize: engineReady ? 1 : 0, busy: engine.state === "searching" || engine.state === "stopping" ? 1 : 0,
      state: engine.state,
      ...(!engineReady ? { error: startupError ?? "Stockfish is unavailable; run bun run doctor" } : {}),
    },
    narrator: { mode: config.NARRATOR_MODE, modelFile: config.NARRATOR_MODEL_PATH, state: "not_implemented" },
    maia: { available: false, ratings: [] },
    db: { ok: dbOk },
  };
  return Response.json(body, { status: body.ok ? 200 : 503 });
}
