// Browser check for analysis-tree integration on the real App: Analyze variations, comments, NAGs and a PGN
// round trip (plus an opening name from a temporary openings.tsv), then a Review side line and Back to game.
// Run `bun run tests/browser/tree-review.ts`, open the printed URL and require "Tree checks passed".
// No engine or model is started; the database and openings file live in a temp dir removed on Ctrl-C/SIGTERM.
import page from "./tree-review.html";
import { mkdtempSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { startServer } from "../../server";
import { loadConfig } from "../../server/config";
import { openDatabase } from "../../server/db";
import { gamesRepository } from "../../server/db/repos/games";
import { reviewsRepository } from "../../server/db/repos/reviews";
import { parsePgnText } from "../../server/chess/pgn";
import { Position } from "../../server/chess/position";
import type { Classification, ReviewPly } from "../../shared/types";

const dir = mkdtempSync(join(tmpdir(), "luna-browser-tree-"));
writeFileSync(join(dir, "openings.tsv"), "eco\tname\tpgn\nC20\tKing's Pawn Game\t1. e4 e5\nB20\tSicilian Defense\t1. e4 c5\n");
const path = join(dir, "app.db"), db = openDatabase(path);
const game = gamesRepository(db).save(parsePgnText("1. e4 e5 2. Nf3 Nc6 3. Bb5 a6 *")[0]!, "pgn", "tree-review-fixture");
const storage = reviewsRepository(db), review = storage.create(game, { gameId: game.id, depth: 16, multipv: 1 });
const classes: Classification[] = ["best", "mistake", "good", "best", "inaccuracy", "blunder"];
for (const entry of game.plies) {
  const position = Position.fromStrictFen(entry.fenBefore), move = position.legalMoves().find(m => m.uci === entry.uci)!;
  const score = { cp: 20, mate: null, winPct: 52 };
  const analysis = { fen: entry.fenBefore, depth: 16, multipv: 1, engine: "fixture", terminal: null, winner: null, score, lines: [{ rank: 1, move, depth: 16, score, pvUci: [move.uci], pvSan: [move.san] }], evidence: null };
  const ply: ReviewPly = { ...entry, color: position.turn, move, bestMove: move, winBefore: 52, winAfter: 48, loss: 4, classification: classes[entry.ply - 1]!, accuracy: 80, flags: [], tags: [], analysis, afterAnalysis: { ...analysis, fen: entry.fenAfter, lines: [] } };
  storage.addPly(review.id, ply, { white: 80, black: 80 });
}
storage.update(review.id, "done", { white: 80, black: 80 }); db.close();

const app = await startServer({ ...loadConfig({ STOCKFISH_PATH: join(dir, "no-stockfish"), ENGINE_POOL_SIZE: "1", NARRATOR_MODE: "template", DB_PATH: path, LOG_LEVEL: "error" }), PORT: 0 });
const server = Bun.serve({ hostname: "127.0.0.1", port: Number(process.env.TREE_TEST_PORT ?? 3052), development: false, routes: {
  "/": page,
  "/test/context": () => Response.json({ reviewId: review.id, plies: game.plies.map(p => ({ ply: p.ply, san: p.san, uci: p.uci, placement: p.fenAfter.split(" ")[0] })) }),
  "/test/result": async req => { console.log(JSON.stringify(await req.json())); return Response.json({ ok: true }); },
}, fetch: req => { const url = new URL(req.url); return fetch(new Request(new URL(url.pathname + url.search, app.server.url), req)); } });
// Warm the HTML bundle once: Bun 1.3.5 can panic when parallel first requests race the lazy bundle.
await (await fetch(server.url)).text();
console.log(`Open ${server.url} for the analysis-tree and Review side-line checks. Data is in ${dir}.`);
let closing = false;
async function close() { if (closing) return; closing = true; await server.stop(true); await app.close(); rmSync(dir, { recursive: true, force: true }); process.exit(0); }
process.once("SIGTERM", () => void close()); process.once("SIGINT", () => void close());
