// Browser check for the Review evaluation graph on a populated 90-ply review.
// Run `bun run tests/browser/eval-graph.ts`, open the printed URL and require "Eval graph checks passed".
// No engine is started (stored review only); everything lives in a temp dir removed on Ctrl-C.
import page from "./eval-graph.html";
import { mkdtempSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { startServer } from "../../server";
import { loadConfig } from "../../server/config";
import { openDatabase } from "../../server/db";
import { gamesRepository } from "../../server/db/repos/games";
import { reviewsRepository } from "../../server/db/repos/reviews";
import { parsePgnText } from "../../server/chess/pgn";
import { Position } from "../../server/chess/position";
import { START_FEN } from "../../shared/constants";
import type { Classification, ReviewPly } from "../../shared/types";

const PLIES = 90;
const dir = mkdtempSync(join(tmpdir(), "luna-browser-eval-graph-"));

/** A deterministic legal game that avoids ending early. */
function gamePgn() {
  let position = Position.fromStrictFen(START_FEN); const sans: string[] = [];
  for (let i = 0; i < PLIES; i++) {
    const legal = position.legalMoves(), ordered = legal.map((_, k) => legal[(i * 13 + 5 + k) % legal.length]!);
    const move = ordered.find(m => position.play(m.uci).legalMoves().length > 0)!;
    sans.push(move.san); position = position.play(move.uci);
  }
  return sans.map((san, i) => i % 2 ? san : `${i / 2 + 1}. ${san}`).join(" ") + " *";
}
const classes: Classification[] = ["best", "good", "inaccuracy", "best", "mistake", "good", "blunder"];
/** White's winning chances after ply n: a wave so the area crosses the midline. */
const white = (n: number) => Math.round(50 + 40 * Math.sin(n / 9));

const path = join(dir, "app.db"), db = openDatabase(path);
const game = gamesRepository(db).save(parsePgnText(gamePgn())[0]!, "pgn", "eval-graph-fixture");
const storage = reviewsRepository(db), review = storage.create(game, { gameId: game.id, depth: 16, multipv: 1 });
for (const entry of game.plies) {
  const position = Position.fromStrictFen(entry.fenBefore), move = position.legalMoves().find(m => m.uci === entry.uci)!;
  const before = white(entry.ply - 1), after = white(entry.ply), mover = (w: number) => position.turn === "w" ? w : 100 - w;
  const score = (w: number) => ({ cp: (w - 50) * 12, mate: null, winPct: w });
  const analysis = { fen: entry.fenBefore, depth: 16, multipv: 1, engine: "fixture", terminal: null, winner: null, score: score(before), lines: [{ rank: 1, move, depth: 16, score: score(before), pvUci: [move.uci], pvSan: [move.san] }], evidence: null };
  const ply: ReviewPly = { ...entry, color: position.turn, move, bestMove: move, winBefore: mover(before), winAfter: mover(after), loss: Math.max(0, mover(before) - mover(after)), classification: classes[entry.ply % classes.length]!, accuracy: 80, flags: [], tags: [], analysis, afterAnalysis: { ...analysis, fen: entry.fenAfter, score: score(after), lines: [] } };
  storage.addPly(review.id, ply, { white: 80, black: 80 });
}
storage.update(review.id, "done", { white: 80, black: 80 }); db.close();

const app = await startServer({ ...loadConfig({ STOCKFISH_PATH: join(dir, "no-stockfish"), ENGINE_POOL_SIZE: "1", NARRATOR_MODE: "template", DB_PATH: path, LOG_LEVEL: "error" }), PORT: 0 });
const server = Bun.serve({ hostname: "127.0.0.1", port: Number(process.env.EVAL_GRAPH_TEST_PORT ?? 3051), development: false, routes: {
  "/": page,
  "/test/context": () => Response.json({ reviewId: review.id, plies: game.plies.map(p => ({ ply: p.ply, san: p.san, uci: p.uci, cp: (white(p.ply) - 50) * 12, placement: p.fenAfter.split(" ")[0] })) }),
  "/test/result": async req => { console.log(JSON.stringify(await req.json())); return Response.json({ ok: true }); },
}, fetch: req => { const url = new URL(req.url); return fetch(new Request(new URL(url.pathname + url.search, app.server.url), req)); } });
// Warm the HTML bundle with one request: Bun 1.3.5 can panic ("Unknown tag: 0") when a browser's parallel first requests race the lazy bundle.
await (await fetch(server.url)).text();
console.log(`Open ${server.url} for the ${PLIES}-ply eval graph check. Data is in ${dir}.`);
let closing = false;
async function close() { if (closing) return; closing = true; await server.stop(true); await app.close(); rmSync(dir, { recursive: true, force: true }); process.exit(0); }
process.once("SIGTERM", () => void close()); process.once("SIGINT", () => void close());
