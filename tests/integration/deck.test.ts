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
async function launch(engineAvailable = true) {
  const dir = mkdtempSync(join(tmpdir(), "luna-deck-")), path = join(dir, "db"), executable = join(dir, "stockfish");
  cleanup.push(() => rmSync(dir, { recursive: true, force: true }));
  writeFileSync(executable, `#!${process.execPath}\nprocess.argv.splice(2,0,"evidence");await import(${JSON.stringify(new URL("../fixtures/fake-uci.ts", import.meta.url).pathname)});\n`); chmodSync(executable, 0o755);
  const db = openDatabase(path), review = reviewFixture(db); db.close();
  const app = await startServer({ ...loadConfig({ NARRATOR_PROVIDER: "llama", STOCKFISH_PATH: engineAvailable ? executable : join(dir, "missing-engine"), ENGINE_POOL_SIZE: "1", NARRATOR_MODE: "template", DB_PATH: path, LOG_LEVEL: "error" }), PORT: 0 }); cleanup.push(() => app.close());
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
test("fresh fake-UCI review yields cards through the API without a narrator", async () => {
  const app = await launch();
  const { reviewId } = await (await app.request("/api/reviews", { pgn: "1.e4 e5 2.Nf3 Nc6 *", side: "b" })).json();
  const { readSse } = await import("../../web/api/stream");
  let finished = false;
  for await (const event of readSse(await app.request(`/api/reviews/${reviewId}/events`))) if (event.event === "done") { expect(JSON.parse(event.data).status).toBe("done"); finished = true; }
  expect(finished).toBe(true);
  const made = await (await app.request("/api/deck/from-review", { reviewId })).json(); expect(made.created).toBeGreaterThan(0);
  const due = await (await app.request("/api/deck/due")).json(); expect(due.every((c: { fen: string }) => c.fen.split(" ")[1] === "b")).toBe(true);
});
test("007 upgrades a populated version-2 database and reopens without losing reviews, cache, cards or logs", async () => {
  const dir = mkdtempSync(join(tmpdir(), "luna-deck-upgrade-")), path = join(dir, "db"); cleanup.push(() => rmSync(dir, { recursive: true, force: true }));
  const old = new Database(path);
  old.exec(await Bun.file(new URL("../../server/db/migrations/001_init.sql", import.meta.url)).text());
  old.exec(await Bun.file(new URL("../../server/db/migrations/005_review.sql", import.meta.url)).text());
  old.query("INSERT INTO analysis_cache VALUES ('key','fen','engine',16,3,'{}',0)").run();
  const review = reviewFixture(old); old.close();
  const { cardsRepository } = await import("../../server/db/repos/cards");
  const { gradeCard } = await import("../../server/training/deck");
  let db = openDatabase(path);
  expect(db.query("SELECT value FROM meta WHERE key='schema_version'").get()).toEqual({ value: "6" });
  const repo = cardsRepository(db), source = cardsFromReview(review); repo.add(source);
  const card = repo.due(20)[0]!, answer = source.find(c => c.fen === card.fen)!;
  repo.grade(card.id, { move: answer.bestUci, ms: 5000, hintsUsed: 0 }, gradeCard); db.close();
  db = openDatabase(path);
  try {
    expect(db.query("SELECT key FROM analysis_cache").get()).toEqual({ key: "key" });
    expect(db.query("SELECT COUNT(*) AS n FROM review_plies").get()).toEqual({ n: 4 });
    expect(cardsRepository(db).stats().total).toBe(4);
    expect(db.query("SELECT reps,last_quality FROM cards WHERE id=?").get(card.id)).toEqual({ reps: 1, last_quality: 4 });
    expect(db.query("SELECT COUNT(*) AS n FROM card_log").get()).toEqual({ n: 1 });
  } finally { db.close(); }
});
test("M5 review without evidence gains ignored_threat from a real fake-UCI null-move probe", async () => {
  const app = await launch();
  const pgn = '[SetUp "1"]\n[FEN "3r3k/8/8/3Q4/8/8/8/4K3 w - - 0 1"]\n\n1. Kf1 *';
  const { reviewId } = await (await app.request("/api/reviews", { pgn, side: "w" })).json();
  const { readSse } = await import("../../web/api/stream");
  for await (const _ of readSse(await app.request(`/api/reviews/${reviewId}/events`))) {}
  expect(await (await app.request("/api/deck/from-review", { reviewId })).json()).toEqual({ created: 1, skipped: 0 });
  const cards = await (await app.request("/api/deck/due")).json(); expect(cards[0].tags).toContain("ignored_threat");
});
test("saved-review deck creation and grading work with no Stockfish or narrator installed", async () => {
  const app = await launch(false);
  expect(await (await app.request("/api/deck/from-review", { reviewId: app.review.id })).json()).toEqual({ created: 4, skipped: 0 });
  const card = (await (await app.request("/api/deck/due")).json())[0], source = cardsFromReview(app.review).find(c => c.fen === card.fen)!;
  const response = await app.request(`/api/deck/${card.id}/grade`, { move: source.bestUci, ms: 5100, hintsUsed: 0 });
  expect(response.status).toBe(200); expect(cardGradeResultSchema.parse(await response.json()).correct).toBe(true);
});
