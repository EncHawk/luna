import { Maia } from "./engine/maia";
import { ReviewJobs } from "./review/job";
import { reviewsRepository } from "./db/repos/reviews";
import { verificationContext } from "./facts/narration";
import { LlamaServer } from "./narrator/llama-server";
import { Narrator } from "./narrator/explain";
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
  try { await engine.start(); }
  catch (error) {
    engineError = `${String(error)}; check STOCKFISH_PATH and run bun run doctor`;
    log.error("Stockfish unavailable", { error: engineError });
  }
  const analyzer = new Analyzer(engine, db ? new AnalysisCache(cacheRepository(db)) : undefined, { depth: config.DEFAULT_DEPTH, multipv: config.DEFAULT_MULTIPV });
  const maia = new Maia(config, analyzer);
  await maia.start();
  if (maia.health.error) log.warn("Maia unavailable", { error: maia.health.error });
  const reviewJobs = db ? new ReviewJobs(analyzer, reviewsRepository(db)) : null;
  const runtime = new LlamaServer(config);
  const narrator = new Narrator(config, runtime, verificationContext);
  if (config.NARRATOR_PRELOAD && config.NARRATOR_MODE !== "template") void runtime.ensureReady(new AbortController().signal).catch(error => log.warn("Narrator unavailable", { error: String(error) }));
  const routes = createRoutes(config, engine, db, log, analyzer, engineError, reviewJobs, narrator, maia);
  const handler = withRequestLog((req: Request) => {
    return Response.json({ error: { code: "not_found", message: "Route not found", details: {} } }, { status: 404 });
  }, log);
  let server: ReturnType<typeof Bun.serve>;
  try {
    server = Bun.serve({
      hostname: "127.0.0.1", port: config.PORT,
      routes: { ...routes, "/": frontend }, fetch: handler,
      development: process.env.NODE_ENV === "development" ? { hmr: true, console: true } : false,
    });
  } catch (error) {
    await reviewJobs?.close(); await runtime.close(); await maia.close(); await engine.kill(); db?.close(); throw error;
  }
  log.info("Server listening", { host: server.hostname, port: server.port, engine: engine.name });
  return {
    server, engine, maia,
    async close() { await server.stop(true); await reviewJobs?.close(); await runtime.close(); await maia.close(); await engine.kill(); db?.close(); },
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
