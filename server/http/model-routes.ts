import { z } from "zod";
import { AppError } from "../../shared/errors";
import { modelFileSchema, modelImportSchema, modelInstallSchema } from "../../shared/model-library";
import { listHubRepo } from "../narrator/huggingface";
import { installedOllama } from "../narrator/ollama";
import { readManifest } from "../narrator/models";
import type { Narrator } from "../narrator/explain";
import type { SettingsService } from "../settings";
import { readJson } from "./middleware";
import { sse } from "./sse";
import { cancelNarrations } from "./handlers/explain";

export function requireLocalModelRequest(req: Request) {
  const url = new URL(req.url), origin = req.headers.get("origin"), host = req.headers.get("host");
  if (url.hostname !== "127.0.0.1" || host !== url.host || origin !== null && origin !== url.origin || req.headers.get("sec-fetch-site") === "cross-site" || req.headers.get("x-model-manager") !== "1") {
    throw new AppError("bad_request", "Model management requires a same-origin loopback request with X-Model-Manager: 1");
  }
}
export function modelRoutes(preferences: SettingsService, route: (method: string, handler: (req: Request) => Response | Promise<Response>) => (req: Request) => Promise<Response>, narrator?: Narrator) {
  const library = preferences.library;
  const guarded = (method: string, action: (req: Request) => Promise<Response>) => route(method, async req => {
    requireLocalModelRequest(req);
    try { return await action(req); }
    catch (error) { if (error instanceof AppError) throw error; throw new AppError("bad_request", error instanceof Error ? error.message : String(error)); }
  });
  return {
    "/api/models": guarded("GET", async () => Response.json({ directory: library.directory, installed: await library.installed(preferences.activePath()), catalog: await readManifest(), download: library.status, ollama: await installedOllama() })),
    "/api/models/hf": guarded("POST", async req => Response.json(await listHubRepo((await readJson(req, z.object({ repo: z.string().min(1).max(300) }).strict())).repo, req.signal))),
    "/api/models/install": guarded("POST", async req => Response.json(await library.install(await readJson(req, modelInstallSchema)))),
    "/api/models/import": guarded("POST", async req => Response.json({ file: await library.importLocal(await readJson(req, modelImportSchema)) })),
    "/api/models/delete": guarded("POST", async req => { await library.remove((await readJson(req, modelFileSchema)).file, preferences.activePath()); return Response.json({ ok: true }); }),
    "/api/models/activate": guarded("POST", async req => {
      const input = await readJson(req, modelFileSchema);
      return Response.json(await preferences.update({ narratorModelFile: input.file, narratorMode: "model", narratorProvider: "llama" }));
    }),
    "/api/models/run": guarded("POST", async req => {
      if (!narrator || preferences.get().narratorMode === "template") throw new Error("Activate a model first");
      if (narrator.runtime.state === "template" && narrator.runtime.reconfigure) { cancelNarrations(narrator); await narrator.runtime.reconfigure(preferences.modelPath()); }
      try { await narrator.runtime.ensureReady(req.signal); }
      catch (error) { return Response.json({ state: "template", error: error instanceof Error ? error.message : String(error) }); }
      return Response.json({ state: narrator.runtime.state, error: null });
    }),
    "/api/models/download/pause": guarded("POST", async () => Response.json(await library.pause())),
    "/api/models/download/resume": guarded("POST", async () => Response.json(await library.resume())),
    "/api/models/download/cancel": guarded("POST", async () => Response.json(await library.cancel())),
    "/api/models/download/events": guarded("GET", async req => sse(req, async (signal, send) => {
      let unsubscribe = () => {};
      try {
        await new Promise<void>(resolve => {
          if (signal.aborted) { resolve(); return; }
          signal.addEventListener("abort", () => resolve(), { once: true });
          unsubscribe = library.subscribe(status => send("progress", status));
        });
      } finally { unsubscribe(); }
    })),
  };
}
