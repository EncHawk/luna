import { afterEach, expect, spyOn, test } from "bun:test";
import { mkdtempSync, readFileSync, rmSync, writeFileSync, chmodSync } from "node:fs";
import { join } from "node:path";
import { tmpdir } from "node:os";
import { UciProcess } from "../../server/engine/uci-process";
import { EnginePool } from "../../server/engine/pool";
import { Analyzer } from "../../server/engine/analyze";
import { AnalysisCache } from "../../server/engine/cache";
import { openDatabase } from "../../server/db";
import { cacheRepository } from "../../server/db/repos/cache";
import { startServer } from "../../server";
import { loadConfig } from "../../server/config";
import { useStore } from "../../web/state/store";
import { forgetAnalyses } from "../../web/state/analysisMemory";
import { START_FEN } from "../../shared/constants";
import { Position } from "../../server/chess/position";
import { analysisResultSchema } from "../../shared/schemas";
import type { AnalysisProgress } from "../../shared/types";

const fixture = new URL("../fixtures/fake-uci.ts", import.meta.url).pathname;
const cleanup: (() => unknown | Promise<unknown>)[] = [];
afterEach(async () => { for (const close of cleanup.splice(0).reverse()) await close(); });
function directory() { const dir = mkdtempSync(join(tmpdir(), "luna-analysis-")); cleanup.push(() => rmSync(dir, { recursive: true, force: true })); return dir; }
async function setup(mode = "analysis", size = 1) {
  const dir = directory(), log = join(dir, "commands");
  const pool = new EnginePool(Array.from({ length: size }, () => new UciProcess(process.execPath, { args: [fixture, mode, log] })));
  await pool.start(); cleanup.push(() => pool.kill());
  const db = openDatabase(join(dir, "cache.db")); cleanup.push(() => db.close());
  const analyzer = new Analyzer(pool, new AnalysisCache(cacheRepository(db)));
  return { pool, analyzer, log, db };
}
async function until(predicate: () => boolean) {
  const end = performance.now() + 2000;
  while (!predicate()) { if (performance.now() > end) throw new Error("Fixture wait timed out"); await Bun.sleep(5); }
}

test("analysis validates legal SAN PVs, ignores bound records and converts black cp/WDL once", async () => {
  const { analyzer } = await setup("analysis-bounds");
  const white = await analyzer.analyze(START_FEN);
  expect(analysisResultSchema.parse(white)).toEqual(white);
  expect(white).toMatchObject({ depth: 18, multipv: 3, terminal: null, score: { cp: 30, winPct: 65, wdl: [400, 500, 100] } });
  expect(white.lines.map(l => l.move.san)).toEqual(["e4", "d4", "Nf3"]);
  expect(white.lines[0]!.pvSan).toEqual(["e4", "e5", "Nf3"]);
  const black = await analyzer.analyze(Position.fromFen(START_FEN).play("e2e4").fen());
  expect(black.lines[0]!.score).toEqual({ cp: -30, mate: null, winPct: 35, wdl: [100, 500, 400] });
});
test("mate sign and terminal winner/stalemate are White-relative and terminals bypass engine", async () => {
  const { analyzer, log } = await setup("analysis-mate");
  expect((await analyzer.analyze(START_FEN)).score).toMatchObject({ mate: -3, winPct: 0 });
  expect((await analyzer.analyze(Position.fromFen(START_FEN).play("e2e4").fen())).score).toMatchObject({ mate: 3, winPct: 100 });
  const before = readFileSync(log, "utf8");
  expect(await analyzer.analyze("7k/6Q1/6K1/8/8/8/8/8 b - - 0 1")).toMatchObject({ terminal: "checkmate", winner: "w", lines: [], score: { mate: 0, winPct: 100 } });
  expect(await analyzer.analyze("7k/5Q2/6K1/8/8/8/8/8 b - - 0 1")).toMatchObject({ terminal: "stalemate", winner: null, score: { cp: 0, winPct: 50 } });
  expect(readFileSync(log, "utf8")).toBe(before);
});
test("persistent cache uses sufficient depth/MultiPV, protects counters and ignores movetime", async () => {
  const { analyzer, pool, db, log } = await setup();
  const first = await analyzer.analyze(START_FEN);
  const before = readFileSync(log, "utf8");
  const restored = new Analyzer(pool, new AnalysisCache(cacheRepository(db)));
  expect(await restored.analyze(START_FEN, { depth: 8, multipv: 1 })).toEqual({ ...first, multipv: 1, lines: first.lines.slice(0, 1) });
  expect(readFileSync(log, "utf8")).toBe(before);
  await restored.analyze(START_FEN.replace("0 1", "99 1"), { depth: 8 });
  await restored.analyze(START_FEN, { movetime: 10 });
  expect(readFileSync(log, "utf8").split("go ").length - 1).toBe(3);
  expect(readFileSync(log, "utf8")).toContain("ucinewgame\nisready");
});
test("stream yields every complete depth 6..18 at <=10Hz, followed by one final result", async () => {
  const { analyzer } = await setup();
  const updates: AnalysisProgress[] = [], times: number[] = [];
  let final;
  for await (const value of analyzer.analyzeStream(START_FEN)) {
    if ("fen" in value) final = value;
    else { updates.push(value); times.push(performance.now()); }
  }
  expect(updates.map(p => p.depth)).toEqual(Array.from({ length: 13 }, (_, i) => i + 6));
  expect(updates.every(p => p.lines.length === 3 && p.lines.every(l => l.depth === p.depth))).toBe(true);
  expect(times.slice(1).every((t, i) => t - times[i]! >= 95)).toBe(true);
  expect(final).toMatchObject({ depth: 18, lines: expect.any(Array) });
});
test("abort drains active pool within 500ms, sends stop and never caches interrupted work", async () => {
  const { analyzer, pool, log, db } = await setup("analysis-hang");
  const controller = new AbortController();
  const work = analyzer.analyze(START_FEN, { signal: controller.signal }).catch(e => e);
  await until(() => readFileSync(log, "utf8").includes("go depth"));
  const start = performance.now(); controller.abort();
  expect(await work).toMatchObject({ code: "aborted" });
  await until(() => pool.busy === 0 && pool.state === "idle");
  expect(performance.now() - start).toBeLessThan(500);
  expect(readFileSync(log, "utf8")).toContain("stop\n");
  expect(db.query("SELECT count(*) AS n FROM analysis_cache").get()).toEqual({ n: 0 });
});
test("illegal engine PV fails without caching or poisoning the pool", async () => {
  const { analyzer, pool, db } = await setup("analysis-illegal");
  await expect(analyzer.analyze(START_FEN)).rejects.toMatchObject({ code: "engine_crashed" });
  await until(() => pool.busy === 0);
  expect(pool.state).toBe("idle");
  expect(db.query("SELECT count(*) AS n FROM analysis_cache").get()).toEqual({ n: 0 });
});

async function http(mode = "analysis") {
  const dir = directory(), path = join(dir, "fake-stockfish"), log = join(dir, "commands");
  writeFileSync(path, `#!/bin/sh\nexec '${process.execPath}' '${fixture}' '${mode}' '${log}'\n`); chmodSync(path, 0o755);
  const app = await startServer({ ...loadConfig({ NARRATOR_PROVIDER: "llama", STOCKFISH_PATH: path, DB_PATH: join(dir, "app.db"), ENGINE_POOL_SIZE: "2", NARRATOR_MODE: "template", LOG_LEVEL: "error" }), PORT: 0 });
  cleanup.push(() => app.close()); return { ...app, log };
}
test("actual HTTP analyze and SSE routes validate inputs and return 3 lines to depth 18", async () => {
  const { server } = await http();
  const url = (path: string) => new URL(path, server.url);
  const query = new URLSearchParams({ fen: START_FEN });
  const stream = await fetch(url(`/api/analyze/stream?${query}`));
  expect(stream.headers.get("content-type")).toBe("text/event-stream");
  expect(stream.headers.get("x-request-id")).toBeTruthy();
  const text = await stream.text();
  expect((text.match(/event: progress/g) ?? []).length).toBe(13);
  const data = text.split("event: done\ndata: ")[1]!.trim();
  expect(analysisResultSchema.parse(JSON.parse(data))).toMatchObject({ depth: 18, multipv: 3, lines: expect.any(Array) });
  const post = (body: unknown) => fetch(url("/api/analyze"), { method: "POST", body: JSON.stringify(body) });
  expect(analysisResultSchema.parse(await (await post({ fen: START_FEN })).json()).lines).toHaveLength(3);
  for (const body of [{ fen: START_FEN, depth: 31 }, { fen: START_FEN, multipv: 6 }]) expect((await post(body)).status).toBe(400);
  expect((await post({ fen: "bad fen" })).status).toBe(422);
  expect((await fetch(url(`/api/analyze/stream?${query}&depth=NaN`))).status).toBe(400);
  expect((await fetch(url("/api/analyze/stream?fen=bad"))).status).toBe(422);
});
test("disconnecting an actual HTTP stream drains pool within 500ms; next position can use it", async () => {
  const { server, engine, log } = await http("analysis-hang");
  const controller = new AbortController();
  const response = await fetch(new URL(`/api/analyze/stream?${new URLSearchParams({ fen: START_FEN })}`, server.url), { signal: controller.signal });
  const reader = response.body!.getReader(); await reader.read();
  const start = performance.now(); controller.abort(); await reader.cancel().catch(() => {});
  await until(() => engine.busy === 0 && engine.state === "idle");
  expect(performance.now() - start).toBeLessThan(500);
  expect(readFileSync(log, "utf8")).toContain("stop\n");
  const next = await fetch(new URL("/api/position", server.url), { method: "POST", body: JSON.stringify({ fen: START_FEN, moves: ["e2e4"] }) });
  expect(next.status).toBe(200);
});

test("making a move through the client store aborts its HTTP search and pool is idle within 500ms", async () => {
  const { server, engine, log } = await http("analysis-hang");
  const realFetch = globalThis.fetch;
  const clientFetch = Object.assign((input: Parameters<typeof fetch>[0], init?: Parameters<typeof fetch>[1]) =>
    realFetch(typeof input === "string" && input.startsWith("/") ? new URL(input, server.url) : input, init), { preconnect: realFetch.preconnect });
  const mock = spyOn(globalThis, "fetch").mockImplementation(clientFetch);
  cleanup.push(() => mock.mockRestore());
  cleanup.push(() => useStore.getState().stopAnalysis());
  forgetAnalyses(); // another test file may have analysed this position, and then nothing is searched
  await useStore.getState().reset(); useStore.getState().startAnalysis();
  await until(() => engine.busy === 1 && readFileSync(log, "utf8").includes("go depth"));
  const start = performance.now();
  await useStore.getState().playMove("e2e4");
  await until(() => engine.busy === 0 && engine.state === "idle");
  expect(performance.now() - start).toBeLessThan(500);
  expect(useStore.getState().view?.turn).toBe("b");
  expect(readFileSync(log, "utf8")).toContain("stop\n");
});
test("returning early from the generator aborts the underlying search", async () => {
  const { analyzer, pool, log } = await setup("analysis-hang");
  const start = performance.now();
  for await (const _ of analyzer.analyzeStream(START_FEN)) break;
  expect(pool.busy).toBe(0); expect(pool.state).toBe("idle");
  expect(performance.now() - start).toBeLessThan(500);
  expect(readFileSync(log, "utf8")).toContain("stop\n");
});
test("timeout fails analysis without cache writes; pool recovers and can be shut down", async () => {
  const engine = new UciProcess(process.execPath, { args: [fixture, "timeout"], timeoutMs: 60 });
  const pool = new EnginePool([engine]); cleanup.push(() => pool.kill()); await pool.start();
  await expect(new Analyzer(pool).analyze(START_FEN, { multipv: 1 })).rejects.toMatchObject({ code: "engine_timeout" });
  expect(pool.busy).toBe(0);
  await until(() => engine.state === "idle");
  expect(pool.size).toBe(1);
});

test("same FEN/settings are independent of pool slot and prior work, with cold depth searches", async () => {
  const { pool, log } = await setup("analysis", 2);
  const analyzer = new Analyzer(pool);
  const [a, b] = await Promise.all([analyzer.analyze(START_FEN, { depth: 8, fresh: false }), analyzer.analyze(START_FEN, { depth: 8, fresh: false })]);
  await analyzer.analyze(Position.fromFen(START_FEN).play("e2e4").fen(), { depth: 8 });
  expect(await analyzer.analyze(START_FEN, { depth: 8, fresh: false })).toEqual(a);
  expect(a).toEqual(b);
  expect(readFileSync(log, "utf8").split("ucinewgame\n").length - 1).toBe(4);
});

test("the live board keeps the hash between moves, returns to its engine, and never feeds repeatable work", async () => {
  const { pool, analyzer, log } = await setup("evidence", 2);
  const resets = () => readFileSync(log, "utf8").split("ucinewgame\n").length - 1;
  const used: unknown[] = [];
  for (const engine of pool.engines) { const search = engine.search.bind(engine); spyOn(engine, "search").mockImplementation((...args) => { used.push(engine); return search(...args); }); }
  const e4 = Position.fromFen(START_FEN).play("e2e4").fen(), e5 = Position.fromFen(e4).play("e7e5").fen();
  await analyzer.analyze(START_FEN, { live: true });
  expect(resets()).toBe(0);
  await analyzer.analyze(e4, { exact: true }); // a review or evidence search takes the other engine
  expect(resets()).toBe(1); expect(used[1]).not.toBe(used[0]);
  await analyzer.analyze(e4, { live: true });
  expect(resets()).toBe(1); expect(used[2]).toBe(used[0]);
  const count = used.length;
  await analyzer.analyze(START_FEN, { live: true }); expect(used).toHaveLength(count); // cached for the board
  await analyzer.analyze(START_FEN); expect(used).toHaveLength(count + 1); expect(resets()).toBe(2); // but searched cleanly elsewhere
  await analyzer.analyze(e5); await analyzer.analyze(e5, { live: true }); expect(used).toHaveLength(count + 2); // clean results do serve the board
});
