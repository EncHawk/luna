import { afterEach, expect, test } from "bun:test";
import { chmodSync, mkdtempSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { Database } from "bun:sqlite";
import { openDatabase } from "../../server/db";
import { loadConfig } from "../../server/config";
import { startServer } from "../../server";
import { cardSchema, cardGradeResultSchema, deckStatsSchema } from "../../shared/schemas";
import { cardsFromReview } from "../../server/training/deck";
import { reviewFixture } from "../fixtures/deck";
const cleanup: (() => void | Promise<unknown>)[] = [];
afterEach(async () => { for (const fn of cleanup.splice(0).reverse()) await fn(); });
async function launch() {
  const dir = mkdtempSync(join(tmpdir(), "luna-deck-")), path = join(dir, "db"), executable = join(dir, "stockfish");
  cleanup.push(() => rmSync(dir, { recursive: true, force: true }));
  writeFileSync(executable, `#!${process.execPath}\nprocess.argv.splice(2,0,"evidence");await import(${JSON.stringify(new URL("../fixtures/fake-uci.ts", import.meta.url).pathname)});\n`); chmodSync(executable, 0o755);
  const db = openDatabase(path), review = reviewFixture(db); db.close();
  const app = await startServer({ ...loadConfig({ STOCKFISH_PATH: executable, ENGINE_POOL_SIZE: "1", NARRATOR_MODE: "template", DB_PATH: path, LOG_LEVEL: "error" }), PORT: 0 }); cleanup.push(() => app.close());
  const request = (route: string, body?: unknown, method?: string) => fetch(new URL(route, app.server.url), { ...(body === undefined ? {} : { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify(body) }), ...(method ? { method } : {}) });
  return { ...app, path, review, request };
}
test("HTTP: completed M5 review -> deduplicated deck -> withheld due answers -> graded reveal, log, stats and persistence", async () => {
  const app = await launch();
  const created = await app.request("/api/deck/from-review", { reviewId: app.review.id });
  expect(created.status).toBe(200); expect(created.headers.get("x-request-id")).toBeTruthy(); expect(await created.json()).toEqual({ created: 4, skipped: 0 });
  expect(await (await app.request("/api/deck/from-review", { reviewId: app.review.id })).json()).toEqual({ created: 0, skipped: 4 });
  const response = await app.request("/api/deck/due?limit=2"), due = await response.json(); expect(due).toHaveLength(2);
  for (const card of due) { cardSchema.parse(card); for (const key of ["bestUci", "accepted", "playedUci", "answer", "analysis"]) expect(card).not.toHaveProperty(key); }
  const card = due[0], source = cardsFromReview(app.review).find(c => c.fen === card.fen)!;
  const graded = await app.request(`/api/deck/${card.id}/grade`, { move: source.bestUci, ms: 4999, hintsUsed: 0 });
  expect(graded.status).toBe(200); const result = cardGradeResultSchema.parse(await graded.json());
  expect(result.correct).toBe(true); expect(result.answer.bestMove.uci).toBe(source.bestUci); expect(result.schedule).toMatchObject({ reps: 1, intervalDays: 1, ease: 2.6, lastQuality: 5 });
  expect((await app.request(`/api/deck/${card.id}/grade`, { move: source.bestUci, ms: 4999, hintsUsed: 0 })).status).toBe(400);
  const next = (await (await app.request("/api/deck/due")).json())[0], wrong = cardsFromReview(app.review).find(c => c.fen === next.fen)!.playedUci;
  const failed = cardGradeResultSchema.parse(await (await app.request(`/api/deck/${next.id}/grade`, { move: wrong, ms: 100, hintsUsed: 0 })).json());
  expect(failed.correct).toBe(false); expect(failed.schedule).toMatchObject({ reps: 0, lapses: 1, intervalDays: 1, lastQuality: 1 });
  const stats = deckStatsSchema.parse(await (await app.request("/api/deck/stats")).json()); expect(stats).toMatchObject({ total: 4, due: 2, newRemaining: 18, byPhase: { opening: 4 } });
  await app.close(); const db = openDatabase(app.path);
  try { expect(db.query("SELECT COUNT(*) AS n FROM card_log").get()).toEqual({ n: 2 }); expect(db.query("SELECT reps,ease FROM cards WHERE id=?").get(card.id)).toEqual({ reps: 1, ease: 2.6 }); }
  finally { db.close(); }
});
test("HTTP validation, side override, unfinished/missing reviews, illegal answers and method errors", async () => {
  const app = await launch();
  for (const body of [{}, { reviewId: app.review.id, side: "white" }, { reviewId: app.review.id, extra: true }]) expect((await app.request("/api/deck/from-review", body)).status).toBe(400);
  expect((await app.request("/api/deck/from-review", { reviewId: "missing" })).status).toBe(404);
  const db = new Database(app.path); db.query("UPDATE reviews SET status='running' WHERE id=?").run(app.review.id);
  expect((await app.request("/api/deck/from-review", { reviewId: app.review.id })).status).toBe(400);
  db.query("UPDATE reviews SET status='done',side='b' WHERE id=?").run(app.review.id); db.close();
  expect(await (await app.request("/api/deck/from-review", { reviewId: app.review.id })).json()).toEqual({ created: 2, skipped: 0 });
  expect(await (await app.request("/api/deck/from-review", { reviewId: app.review.id, side: "w" })).json()).toEqual({ created: 2, skipped: 0 });
  for (const query of ["limit=0", "limit=101", "limit=1.5", "other=1"]) expect((await app.request(`/api/deck/due?${query}`)).status).toBe(400);
  expect((await app.request("/api/deck/stats", {})).status).toBe(405);
  const card = (await (await app.request("/api/deck/due")).json())[0];
  for (const body of [{ move: "a1a8", ms: -1, hintsUsed: 0 }, { move: "a1a8", ms: 1, hintsUsed: 4 }, { move: "a1a8", ms: 1, hintsUsed: 0, quality: 5 }]) expect((await app.request(`/api/deck/${card.id}/grade`, body)).status).toBe(400);
  expect((await app.request(`/api/deck/${card.id}/grade`, { move: "a1a8", ms: 1, hintsUsed: 0 })).status).toBe(422);
  expect((await app.request("/api/deck/missing/grade", { move: "a2a3", ms: 1, hintsUsed: 0 })).status).toBe(404);
  expect((await (await app.request("/api/deck/due")).json())).toHaveLength(4);
});
