import { availableMemory } from "../../narrator/memory";
import type { Maia } from "../../engine/maia";
import type { ModelRuntime } from "../../narrator/client";
import type { Database } from "bun:sqlite";
import type { Health } from "../../../shared/types";
import type { Config } from "../../config";
import { databaseHealthy } from "../../db";
import type { EnginePool } from "../../engine/pool";

export function health(config: Config, engine: EnginePool, db: Database | null, startupError?: string, runtime?: ModelRuntime, maia?: Maia, luna?: Health["luna"]): Response {
  const engineReady = engine.state === "idle" || engine.state === "searching" || engine.state === "stopping";
  const dbOk = databaseHealthy(db);
  const body: Health = {
    ok: engineReady && dbOk,
    engine: {
      name: engine.name, version: engine.version,
      poolSize: engine.size, busy: engine.busy,
      state: engine.state,
      ...(!engineReady ? { error: startupError ?? "Stockfish is unavailable; run bun run doctor" } : {}),
    },
    narrator: {
      mode: config.NARRATOR_MODE, modelFile: runtime?.modelFile ?? config.NARRATOR_MODEL_PATH, memory: availableMemory(),
      state: config.NARRATOR_MODE === "template" ? "template" : (runtime?.state as Health["narrator"]["state"] ?? "idle"),
      ...(runtime?.error ? { error: runtime.error } : {}),
    },
    ...(luna ? { luna } : {}),
    maia: maia?.health ?? { available: false, ratings: [] },
    db: { ok: dbOk },
  };
  return Response.json(body, { status: body.ok ? 200 : 503 });
}
