import compactPage from "./compact.html";
import compactFrame from "./compact-frame.html";
import page from "./levels.html";
import { chmodSync, mkdtempSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { startServer } from "../../server";
import { loadConfig } from "../../server/config";
import { openDatabase } from "../../server/db";
import { cardsRepository } from "../../server/db/repos/cards";
import { cardsFromReview } from "../../server/training/deck";
import { reviewFixture } from "../fixtures/deck";
import { warmUp } from "./warm";
const dir = mkdtempSync(join(tmpdir(), "luna-browser-levels-"));
function fixture(name: string, file: string, mode: string) {
  const binary = join(dir, name);
  writeFileSync(binary, `#!/bin/sh\nexec '${process.execPath}' '${new URL(`../fixtures/${file}`, import.meta.url).pathname}' '${mode}' '${join(dir, name + ".log")}' "$@"\n`);
  chmodSync(binary, 0o755); return binary;
}
const stockfish = fixture("stockfish", "fake-uci.ts", "evidence-socratic"), lc0 = fixture("lc0", "fake-lc0.ts", "normal");
writeFileSync(join(dir, "maia-1500.pb.gz"), "fake fixture weights");
const path = join(dir, "app.db"), db = openDatabase(path), review = reviewFixture(db);
cardsRepository(db).add(cardsFromReview(review)); db.close();
const app = await startServer({ ...loadConfig({ STOCKFISH_PATH: stockfish, ENGINE_POOL_SIZE: "1", DEFAULT_DEPTH: "8", DEFAULT_MULTIPV: "1", NARRATOR_MODE: "template", DB_PATH: path, LC0_PATH: lc0, MAIA_WEIGHTS_DIR: dir, LOG_LEVEL: "error" }), PORT: 0 });
const requests: { route: string; level: string }[] = [];
const server = Bun.serve({ hostname: "127.0.0.1", port: Number(process.env.LEVEL_TEST_PORT ?? 3049), development: false, routes: {
  "/": page,
  "/compact": compactPage,
  "/compact-frame": compactFrame,
  "/test/context": () => Response.json({ reviewId: review.id }),
  "/test/requests": () => Response.json(requests),
  "/test/result": async req => { console.log(JSON.stringify(await req.json())); return Response.json({ ok: true }); },
}, async fetch(req) {
  const url = new URL(req.url);
  if (req.method === "POST" && (url.pathname.endsWith("/explain") || url.pathname === "/api/socratic/hint")) {
    const body = await req.clone().json(); requests.push({ route: url.pathname, level: body.level ?? body.explanationLevel });
  }
  return fetch(new Request(new URL(url.pathname + url.search, app.server.url), req));
} });
await warmUp(server.url, ["/", "/compact", "/compact-frame"]);
console.log(`Open ${server.url} for production-App level persistence checks. All fixtures and data are in ${dir}.`);
let closing = false;
async function close() { if (closing) return; closing = true; await server.stop(true); await app.close(); rmSync(dir, { recursive: true, force: true }); }
process.once("SIGTERM", () => void close()); process.once("SIGINT", () => void close());
