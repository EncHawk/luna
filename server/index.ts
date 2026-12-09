import type { Database } from "bun:sqlite";
import { loadConfig } from "./config";
import { createLogger } from "./log";
import { openDatabase } from "./db";
import { UciProcess } from "./engine/uci-process";
import { createRoutes } from "./http/routes";
import { withRequestLog } from "./http/middleware";

export async function startServer(config = loadConfig()) {
  // Keep the binding invariant even for callers supplying their own config object.
  if (config.HOST !== "127.0.0.1") throw new Error("HOST must be 127.0.0.1");
  const log = createLogger(config.LOG_LEVEL);
  const engine = new UciProcess(config.STOCKFISH_PATH, {
    threads: config.ENGINE_THREADS, hashMb: config.ENGINE_HASH_MB, timeoutMs: config.ENGINE_TIMEOUT_MS,
  });
  let db: Database | null = null;
  let engineError: string | undefined;
  try { db = openDatabase(config.DB_PATH); }
  catch (error) { log.error("Database unavailable", { error: String(error) }); }
  try { await engine.start(); }
  catch (error) {
    engineError = `${String(error)}; check STOCKFISH_PATH and run bun run doctor`;
    log.error("Stockfish unavailable", { error: engineError });
  }
  const routes = createRoutes(config, engine, db, log, engineError);
  const handler = withRequestLog((req: Request) => {
    const path = new URL(req.url).pathname;
    const method = path === "/api/health" ? "GET" : ["/api/position", "/api/import/fen"].includes(path) ? "POST" : null;
    if (method) {
      return Response.json({ error: { code: "bad_request", message: "Method not allowed", details: {} } }, { status: 405, headers: { Allow: method } });
    }
    return Response.json({ error: { code: "not_found", message: "Route not found", details: {} } }, { status: 404 });
  }, log);
  let server: ReturnType<typeof Bun.serve>;
  try {
    server = Bun.serve({ hostname: "127.0.0.1", port: config.PORT, routes, fetch: handler });
  } catch (error) {
    await engine.kill(); db?.close(); throw error;
  }
  log.info("Server listening", { host: server.hostname, port: server.port, engine: engine.name });
  return {
    server, engine,
    async close() { await server.stop(true); await engine.kill(); db?.close(); },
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
