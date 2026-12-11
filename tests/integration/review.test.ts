import { afterEach, expect, spyOn, test } from "bun:test";
import { chmodSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { Database } from "bun:sqlite";
import { startServer } from "../../server";
import { loadConfig } from "../../server/config";
import { Analyzer } from "../../server/engine/analyze";
import { openDatabase } from "../../server/db";
import { reviewsRepository } from "../../server/db/repos/reviews";
import { gameSchema, gameSummarySchema, reviewSchema, reviewPlySchema } from "../../shared/schemas";
import { parsePgnText } from "../../server/chess/pgn";
import { readSse } from "../../web/api/stream";
const fixture = new URL("../fixtures/fake-uci.ts", import.meta.url).pathname;
const pgn = parsePgnText(await Bun.file(new URL("../fixtures/imports/lichess.pgn", import.meta.url)).text())[0]!.pgn;
const cleanup: (() => Promise<unknown> | void)[] = [];
afterEach(async () => { for (const close of cleanup.splice(0).reverse()) await close(); });
async function launch(mode = "evidence") {
  const dir = mkdtempSync(join(tmpdir(), "luna-review-")), executable = join(dir, "stockfish"), log = join(dir, "commands"), path = join(dir, "app.db");
  cleanup.push(() => rmSync(dir, { recursive: true, force: true }));
  writeFileSync(executable, `#!${process.execPath}\nprocess.argv.splice(2,0,${JSON.stringify(mode)},${JSON.stringify(log)}); await import(${JSON.stringify(fixture)});\n`); chmodSync(executable, 0o755);
  const config = { ...loadConfig({ NARRATOR_PROVIDER: "llama", ENGINE_POOL_SIZE: "1", STOCKFISH_PATH: executable, DB_PATH: path, NARRATOR_MODE: "template", LOG_LEVEL: "error" }), PORT: 0 };
  const app = await startServer(config); cleanup.push(() => app.close());
  const request = (route: string, body?: unknown, method?: string) => fetch(new URL(route, app.server.url), { ...(body === undefined ? {} : { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify(body) }), ...(method ? { method } : {}) });
  return { ...app, config, path, log, request };
}
async function until(check: () => Promise<boolean>, message: string) {
  const deadline = Date.now() + 3000;
  while (!await check()) { if (Date.now() > deadline) throw new Error(message); await Bun.sleep(10); }
}
test("40-move game: live progress, 81 analyses, stored scores/plies and persisted reload", async () => {
  const app = await launch(), analyze = spyOn(Analyzer.prototype, "analyze"); cleanup.push(() => analyze.mockRestore());
  const imported = await app.request("/api/import/pgn", { pgn, side: "b" }); expect(imported.status).toBe(200);
  const games = (await imported.json()).map((g: unknown) => gameSummarySchema.parse(g)); expect(games).toHaveLength(1); expect(games[0].plyCount).toBe(80); expect(games[0].side).toBe("b");
  const gameId = games[0].id, game = gameSchema.parse(await (await app.request(`/api/games/${gameId}`)).json());
  const duplicate = await (await app.request("/api/import/pgn", { pgn })).json(); expect(duplicate[0].id).toBe(gameId);
  const response = await app.request("/api/reviews", { gameId }); expect(response.status).toBe(202); const { reviewId } = await response.json();
  const stream = await app.request(`/api/reviews/${reviewId}/events`); expect(stream.headers.get("Content-Type")).toBe("text/event-stream"); expect(stream.headers.get("X-Request-Id")).toBeTruthy();
  let firstLive = false, moves = 0, done = false; const progress: number[] = [];
  for await (const event of readSse(stream)) {
    const data = JSON.parse(event.data);
    if (event.event === "progress") progress.push(data.done);
    if (event.event === "move") {
      const ply = reviewPlySchema.parse(data); expect(ply.ply).toBe(++moves); expect(ply.fenBefore).toBe(game.plies[moves - 1]!.fenBefore);
      if (!firstLive) { const state = reviewSchema.parse(await (await app.request(`/api/reviews/${reviewId}`)).json()); expect(state.status).toBe("running"); expect(state.progress.done).toBeLessThan(80); firstLive = true; }
    }
    if (event.event === "done") { const result = reviewSchema.parse(data); expect(result).toMatchObject({ status: "done", progress: { done: 80, total: 80 }, side: "b" }); expect(result.plies).toHaveLength(80); expect(Object.values(result.counts).reduce((a,b) => a+b, 0)).toBe(80); expect(result.accuracy.white).not.toBeNull(); expect(result.accuracy.black).not.toBeNull(); done = true; }
  }
  expect(firstLive && done).toBe(true); expect(moves).toBe(80); expect(progress.at(-1)).toBe(80);
  expect(analyze).toHaveBeenCalledTimes(81); expect(analyze.mock.calls.every(call => call[1]?.priority === 1 && call[1]?.depth === 16 && call[1]?.multipv === 3 && call[1]?.exact)).toBe(true);
  expect(readFileSync(app.log, "utf8").match(/go depth 16/g)).toHaveLength(81); expect(app.engine.busy).toBe(0);
  await app.close();
  const db = openDatabase(app.path); try { expect(reviewsRepository(db).get(reviewId).plies).toHaveLength(80); } finally { db.close(); }
}, 20000);
test("review validation, inline PGN, game pagination, GET/DELETE cascade and stored event replay", async () => {
  const app = await launch();
  for (const input of [{}, { gameId: "x", pgn: "1.e4 *" }, { pgn: "1.e4 *", depth: 9 }, { pgn: "1.e4 *", multipv: 6 }]) expect((await app.request("/api/reviews", input)).status).toBe(400);
  expect((await app.request("/api/reviews", { gameId: "missing" })).status).toBe(404);
  expect((await app.request("/api/reviews", { pgn: "1.e4 *\n\n1.d4 *" })).status).toBe(400);
  expect((await app.request("/api/import/pgn", { pgn: "1.e5 *" })).status).toBe(422);
  const { reviewId } = await (await app.request("/api/reviews", { pgn: "1.e4 e5 *" })).json();
  let result;
  for await (const event of readSse(await app.request(`/api/reviews/${reviewId}/events`))) if (event.event === "done") result = reviewSchema.parse(JSON.parse(event.data));
  expect(result!.status).toBe("done");
  const replay = []; for await (const event of readSse(await app.request(`/api/reviews/${reviewId}/events`))) replay.push(event.event);
  expect(replay).toEqual(["progress", "move", "move", "done"]);
  expect((await (await app.request("/api/games?limit=1&offset=1")).json())).toEqual([]); expect((await app.request("/api/games?limit=0")).status).toBe(400);
  expect((await app.request(`/api/games/${result!.gameId}`, undefined, "PUT")).status).toBe(405);
  expect((await app.request(`/api/games/${result!.gameId}`, undefined, "DELETE")).status).toBe(200);
  expect((await app.request(`/api/reviews/${reviewId}`)).status).toBe(404);
  expect((await app.request("/api/reviews/missing/events")).status).toBe(404);
});
test("cancelling a hung review stops and drains the engine, retaining partial state", async () => {
  const app = await launch("evidence-hang");
  const { reviewId } = await (await app.request("/api/reviews", { pgn: "1.e4 e5 *" })).json();
  await until(async () => readFileSync(app.log, "utf8").includes("go depth"), "Review never searched");
  expect((await app.request(`/api/reviews/${reviewId}/cancel`, {})).status).toBe(200);
  expect(reviewSchema.parse(await (await app.request(`/api/reviews/${reviewId}`)).json())).toMatchObject({ status: "cancelled", progress: { done: 0, total: 2 } });
  expect(readFileSync(app.log, "utf8")).toContain("stop\n"); expect(app.engine.busy).toBe(0);
  expect((await app.request(`/api/reviews/${reviewId}/cancel`, {})).status).toBe(200);
});
test("disconnecting the final review subscriber cancels active work", async () => {
  const app = await launch("evidence-hang"), { reviewId } = await (await app.request("/api/reviews", { pgn: "1.e4 e5 *" })).json();
  const controller = new AbortController();
  const response = await fetch(new URL(`/api/reviews/${reviewId}/events`, app.server.url), { signal: controller.signal }), reader = response.body!.getReader(); await reader.read(); controller.abort(); await reader.cancel().catch(() => {});
  await until(async () => (await (await app.request(`/api/reviews/${reviewId}`)).json()).status === "cancelled", "Disconnected review was not cancelled");
  expect(app.engine.busy).toBe(0);
});
test("delete drains running jobs before cascade; engine failure is persisted and streamed", async () => {
  const app = await launch("evidence-hang"), { reviewId } = await (await app.request("/api/reviews", { pgn: "1.e4 *" })).json();
  const review = await (await app.request(`/api/reviews/${reviewId}`)).json();
  expect((await app.request(`/api/games/${review.gameId}`, undefined, "DELETE")).status).toBe(200);
  expect((await app.request(`/api/reviews/${reviewId}`)).status).toBe(404);
  const fail = spyOn(Analyzer.prototype, "analyze").mockRejectedValue(new Error("scripted engine failure")); cleanup.push(() => fail.mockRestore());
  const started = await (await app.request("/api/reviews", { pgn: "1.d4 *" })).json();
  for await (const event of readSse(await app.request(`/api/reviews/${started.reviewId}/events`))) if (event.event === "done") expect(JSON.parse(event.data)).toMatchObject({ status: "failed", error: "scripted engine failure" });
});
test("migration upgrades v1 without losing cache; restart marks interrupted jobs failed", async () => {
  const dir = mkdtempSync(join(tmpdir(), "luna-review-migration-")), path = join(dir, "db"); cleanup.push(() => rmSync(dir, { recursive: true, force: true }));
  const old = new Database(path); old.exec(await Bun.file(new URL("../../server/db/migrations/001_init.sql", import.meta.url)).text()); old.query("INSERT INTO analysis_cache VALUES ('key','fen','engine',16,3,'{}',0)").run(); old.close();
  const db = openDatabase(path); cleanup.push(() => db.close());
  expect(db.query("SELECT value FROM meta WHERE key='schema_version'").get()).toEqual({ value: "6" }); expect(db.query("SELECT key FROM analysis_cache").get()).toEqual({ key: "key" });
  const app = await launch(), { reviewId } = await (await app.request("/api/reviews", { pgn: "1.e4 *" })).json();
  await app.close(); const reopened = openDatabase(app.path); try { reopened.query("UPDATE reviews SET status='running' WHERE id=?").run(reviewId); expect(reviewsRepository(reopened).get(reviewId)).toMatchObject({ status: "failed", error: "Review interrupted by server restart" }); } finally { reopened.close(); }
});

test("recorded online imports pass through HTTP storage, side detection, dedupe and rate-limit errors", async () => {
  const app = await launch(), realFetch = globalThis.fetch;
  const lichess = await Bun.file(new URL("../fixtures/imports/lichess.pgn", import.meta.url)).text();
  const chesscom = await Bun.file(new URL("../fixtures/imports/chesscom.json", import.meta.url)).text();
  let limited = false;
  const mock = spyOn(globalThis, "fetch").mockImplementation(Object.assign((input: Parameters<typeof fetch>[0], init?: Parameters<typeof fetch>[1]) => {
    const url = String(input);
    if (url.startsWith("https://lichess.org/")) return Promise.resolve(limited ? new Response("", { status: 429 }) : new Response(lichess));
    if (url.startsWith("https://api.chess.com/")) return Promise.resolve(new Response(chesscom));
    return realFetch(input, init);
  }, { preconnect: realFetch.preconnect })); cleanup.push(() => mock.mockRestore());
  const input = { username: "drnykterstein", max: 2 };
  const first = await (await app.request("/api/import/lichess", input)).json(); expect(first).toHaveLength(2);
  expect(first.every((g: { source: string; side: string }) => g.source === "lichess" && ["w", "b"].includes(g.side))).toBe(true);
  const duplicate = await (await app.request("/api/import/lichess", input)).json(); expect(duplicate.map((g: { id: string }) => g.id)).toEqual(first.map((g: { id: string }) => g.id));
  const archive = await (await app.request("/api/import/chesscom", { username: "HiKaRu", year: 2026, month: 1 })).json();
  expect(archive).toHaveLength(2); expect(archive.every((g: { source: string; side: string }) => g.source === "chesscom" && ["w", "b"].includes(g.side))).toBe(true);
  expect((await app.request("/api/import/chesscom", { username: "A", year: 2026, month: 13 })).status).toBe(400);
  limited = true; const response = await app.request("/api/import/lichess", input);
  expect(response.status).toBe(502); expect(await response.json()).toMatchObject({ error: { code: "upstream_error", details: { retryAfter: 60 } } });
  expect(await (await app.request("/api/games")).json()).toHaveLength(4);
});
