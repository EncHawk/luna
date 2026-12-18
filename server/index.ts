import { dirname, join } from "node:path";
import { FileGapLog } from "./narrator/gaps";
import { SettingsService } from "./settings";
import { cancelNarrations } from "./http/handlers/explain";
import { Maia } from "./engine/maia";
import { ReviewJobs } from "./review/job";
import { reviewsRepository } from "./db/repos/reviews";
import { verificationContext } from "./facts/narration";
import { NarratorRuntime } from "./narrator/provider";
import { LlamaServer } from "./narrator/llama-server";
import { Narrator } from "./narrator/explain";
import { OllamaRuntime } from "./narrator/ollama";
import { LunaInsights } from "./insights/luna";
import type { Database } from "bun:sqlite";
import { loadConfig } from "./config";
import { createLogger } from "./log";
import { openDatabase } from "./db";
import { EnginePool } from "./engine/pool";
import { Analyzer } from "./engine/analyze";
import { AnalysisCache } from "./engine/cache";
import { cacheRepository } from "./db/repos/cache";
import { UciProcess } from "./engine/uci-process";
import { createRoutes } from "./http/routes";
import { withRequestLog } from "./http/middleware";
import frontend from "../web/index.html";

export async function startServer(config = loadConfig()) {
  // Keep the binding invariant even for callers supplying their own config object.
  if (config.HOST !== "127.0.0.1") throw new Error("HOST must be 127.0.0.1");
  const log = createLogger(config.LOG_LEVEL);
  const engine = new EnginePool(Array.from({ length: config.ENGINE_POOL_SIZE }, () => new UciProcess(config.STOCKFISH_PATH, {
    threads: config.ENGINE_THREADS, hashMb: config.ENGINE_HASH_MB, timeoutMs: config.ENGINE_TIMEOUT_MS,
  })));
  let db: Database | null = null;
  let engineError: string | undefined;
  try { db = openDatabase(config.DB_PATH); }
  catch (error) { log.error("Database unavailable", { error: String(error) }); }
  let preferences: SettingsService;
  try { preferences = new SettingsService(db, config); } catch (error) { db?.close(); throw error; }
  const saved = preferences.get();
  const effectiveConfig = { ...config, NARRATOR_MODE: saved.narratorMode, NARRATOR_MODEL_PATH: preferences.modelPath() };
  const analysisDefaults = { depth: saved.depth, multipv: saved.multipv };
  try { await engine.start(); }
  catch (error) {
    engineError = `${String(error)}; check STOCKFISH_PATH and run bun run doctor`;
    log.error("Stockfish unavailable", { error: engineError });
  }
  const analyzer = new Analyzer(engine, db ? new AnalysisCache(cacheRepository(db)) : undefined, analysisDefaults);
  const maia = new Maia(config, analyzer);
  await maia.start();
  if (maia.health.error) log.warn("Maia unavailable", { error: maia.health.error });
  const reviewJobs = db ? new ReviewJobs(analyzer, reviewsRepository(db)) : null;
  const runtime = new NarratorRuntime(new LlamaServer(effectiveConfig, { inspect: (path, signal) => preferences.library.inspect(path, signal) }), saved.narratorProvider, effectiveConfig.NARRATOR_CTX);
  const narrator = new Narrator(effectiveConfig, runtime, verificationContext, 15000, config.DB_PATH === ":memory:" ? undefined : new FileGapLog(join(dirname(config.DB_PATH), "narration-gaps.jsonl")));
  preferences.apply = async (next, previous) => {
    if (next.narratorMode !== previous.narratorMode || next.narratorModelFile !== previous.narratorModelFile || next.narratorProvider !== previous.narratorProvider) {
      cancelNarrations(narrator); await runtime.reconfigure(preferences.modelPath(next), next.narratorProvider); narrator.setMode(next.narratorMode);
      effectiveConfig.NARRATOR_MODE = next.narratorMode; effectiveConfig.NARRATOR_MODEL_PATH = preferences.modelPath(next);
    }
    analysisDefaults.depth = next.depth; analysisDefaults.multipv = next.multipv;
  };
  if (effectiveConfig.NARRATOR_PRELOAD && effectiveConfig.NARRATOR_MODE !== "template") void runtime.ensureReady(new AbortController().signal).catch(error => log.warn("Narrator unavailable", { error: String(error) }));
  // Luna, the fine-tuned Insights model, served by the local Ollama daemon (models/luna.Modelfile).
  const lunaRuntime = new OllamaRuntime(4096, config.LUNA_MODEL, "create it with: ollama create luna -f models/luna.Modelfile");
  const insights = new LunaInsights(lunaRuntime);
  const routes = createRoutes(effectiveConfig, engine, db, log, analyzer, engineError, reviewJobs, narrator, maia, preferences, insights);
  const handler = withRequestLog((req: Request) => {
    return Response.json({ error: { code: "not_found", message: "Route not found", details: {} } }, { status: 404 });
  }, log);
  let server: ReturnType<typeof Bun.serve>;
  try {
    server = Bun.serve({
      hostname: "127.0.0.1", port: config.PORT,
      idleTimeout: 60, // SSE heartbeats run every 15s, beyond Bun's default 10s idle limit.
      routes: { ...routes, "/": frontend }, fetch: handler,
      development: process.env.NODE_ENV === "development" ? { hmr: true, console: true } : false,
    });
  } catch (error) {
    await preferences.library.close(); await reviewJobs?.close(); await runtime.close(); await maia.close(); await engine.kill(); db?.close(); throw error;
  }
  log.info("Server listening", { host: server.hostname, port: server.port, engine: engine.name });
  return {
    server, engine, maia,
    async close() { await server.stop(true); await preferences.library.close(); await reviewJobs?.close(); await runtime.close(); await lunaRuntime.stop(); await maia.close(); await engine.kill(); db?.close(); },
  };
}

if (import.meta.main) {
  try {
    const app = await startServer();
    let closing = false;
    const shutdown = async () => {
      if (closing) return;
      closing = true;
      await app.close();
    };
    process.once("SIGINT", shutdown);
    process.once("SIGTERM", shutdown);
  } catch (error) {
    console.error(String(error));
    process.exitCode = 1;
  }
}
