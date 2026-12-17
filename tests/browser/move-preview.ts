import page from "./move-preview.html";
import phone from "./move-preview-phone.html";
import phoneApp from "./move-preview-app.html";
import { chmodSync, mkdtempSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { startServer } from "../../server";
import { loadConfig } from "../../server/config";
import { warmUp } from "./warm";
// Production App + Prep Studio API with a scripted fake UCI engine that deepens progressively (no real engine/model).
// Desktop checks: open "/". Phone checks (390x844 viewport, touch long-press): open "/phone".
const dir = mkdtempSync(join(tmpdir(), "luna-browser-move-preview-"));
function fixture(name: string, file: string, mode: string) {
  const binary = join(dir, name);
  writeFileSync(binary, `#!/bin/sh\nexec '${process.execPath}' '${new URL(`../fixtures/${file}`, import.meta.url).pathname}' '${mode}' '${join(dir, name + ".log")}' "$@"\n`);
  chmodSync(binary, 0o755); return binary;
}
const stockfish = fixture("stockfish", "fake-uci.ts", "analysis-demo"), lc0 = fixture("lc0", "fake-lc0.ts", "normal");
writeFileSync(join(dir, "maia-1500.pb.gz"), "fake fixture weights");
const app = await startServer({ ...loadConfig({ STOCKFISH_PATH: stockfish, ENGINE_POOL_SIZE: "1", DEFAULT_DEPTH: "10", DEFAULT_MULTIPV: "3", NARRATOR_MODE: "template", DB_PATH: join(dir, "app.db"), LC0_PATH: lc0, MAIA_WEIGHTS_DIR: dir, LOG_LEVEL: "error" }), PORT: 0 });
const server = Bun.serve({ hostname: "127.0.0.1", port: Number(process.env.MOVE_PREVIEW_PORT ?? 3052), development: false, routes: {
  "/": page, "/phone": phone, "/phone-app": phoneApp,
  "/test/result": async req => { console.log(JSON.stringify(await req.json())); return Response.json({ ok: true }); },
}, fetch: req => { const url = new URL(req.url); return fetch(new Request(new URL(url.pathname + url.search, app.server.url), req)); } });
await warmUp(server.url, ["/", "/phone", "/phone-app"]);
console.log(`Open ${server.url} for desktop move-preview checks and ${server.url}phone for the 390px touch checks. All fixtures and data are in ${dir}.`);
let closing = false;
async function close() { if (closing) return; closing = true; await server.stop(true); await app.close(); rmSync(dir, { recursive: true, force: true }); }
process.once("SIGTERM", () => void close()); process.once("SIGINT", () => void close());
