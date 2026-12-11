import { mkdtempSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { afterEach, expect, test } from "bun:test";
import { EnginePool } from "../../server/engine/pool";
import { UciProcess } from "../../server/engine/uci-process";
import { cacheKey, AnalysisCache } from "../../server/engine/cache";
import { cacheRepository } from "../../server/db/repos/cache";
import { openDatabase } from "../../server/db";
import { Analyzer } from "../../server/engine/analyze";
import { START_FEN } from "../../shared/constants";
import { forSide, winPct } from "../../shared/winprob";

const pools: EnginePool[] = [];
afterEach(async () => { await Promise.all(pools.splice(0).map(p => p.kill())); });
async function pool(size = 1, mode = "normal") {
  const fixture = new URL("../fixtures/fake-uci.ts", import.meta.url).pathname;
  const value = new EnginePool(Array.from({ length: size }, () => new UciProcess(process.execPath, { args: [fixture, mode] })));
  pools.push(value); await value.start(); return value;
}
const gate = () => Promise.withResolvers<void>();
const tick = () => Bun.sleep(10);
test("priority then FIFO order, task failures release leases", async () => {
  const p = await pool(), hold = gate(), order: string[] = [];
  const first = p.run(0, () => hold.promise);
  const tasks = ([ [2, "probe"], [1, "review"], [0, "click-a"], [0, "click-b"] ] as const).map(([priority, name]) => p.run(priority, async () => { order.push(name); }));
  hold.resolve(); await first; await Promise.all(tasks);
  expect(order).toEqual(["click-a", "click-b", "review", "probe"]);
  await expect(p.run(0, async () => { throw new Error("task failed"); })).rejects.toThrow("task failed");
  await tick(); expect(p.busy).toBe(0);
});
test("review reservation keeps one slot available for interactive work", async () => {
  const p = await pool(2), hold = gate(); let second = false, interactive = false;
  const first = p.run(1, () => hold.promise);
  const next = p.run(1, async () => { second = true; });
  await tick(); expect(p.busy).toBe(1); expect(second).toBe(false);
  await p.run(0, async () => { interactive = true; });
  expect(interactive).toBe(true); expect(second).toBe(false);
  hold.resolve(); await Promise.all([first, next]); expect(second).toBe(true);
});
test("queued abort never runs task, shutdown rejects queued requests", async () => {
  const p = await pool(), hold = gate(); const first = p.run(0, () => hold.promise);
  const controller = new AbortController(); let ran = false;
  const queued = p.run(0, async () => { ran = true; }, controller.signal).catch(e => e);
  controller.abort(); expect(await queued).toMatchObject({ code: "aborted" }); expect(ran).toBe(false);
  const abandoned = p.run(0, async () => {}).catch(e => e);
  await p.kill(); expect(await abandoned).toMatchObject({ code: "engine_unavailable" });
  hold.resolve(); await first;
});
test("pool waits for stop/bestmove even when a task throws during its search", async () => {
  const p = await pool(1, "waitstop");
  const failed = p.run(0, async engine => { void engine.search(START_FEN, { depth: 4 }); throw new Error("caller failure"); }).catch(e => e);
  const next = p.run(0, async engine => { expect(engine.state).toBe("idle"); });
  expect(await failed).toBeInstanceOf(Error); await next; await tick(); expect(p.busy).toBe(0);
});
test("win probability curve, WDL, mate and side conversion", () => {
  expect(winPct({ cp: 0 })).toBe(50);
  for (const cp of [30, 100, 900]) expect(winPct({ cp }) + winPct({ cp: -cp })).toBeCloseTo(100);
  expect(winPct({ cp: 100000 })).toBeCloseTo(100);
  expect(winPct({ mate: -2 }, [1000, 0, 0])).toBe(0);
  expect(winPct({ cp: 10 }, [400, 500, 100])).toBe(65);
  const s = { cp: 40, mate: null, winPct: 60, wdl: [200, 800, 0] as [number, number, number] };
  expect(forSide(forSide(s, "b"), "b")).toEqual(s);
});
test("cache keys omit clocks, include settings/MultiPV; persistent rows prune oldest", async () => {
  expect(cacheKey(START_FEN, "engine", 3)).toBe(cacheKey(START_FEN.replace("0 1", "99 2"), "engine", 3));
  expect(cacheKey(START_FEN, "engine", 3)).not.toBe(cacheKey(START_FEN, "other engine", 3));
  expect(cacheKey(START_FEN, "engine", 3)).not.toBe(cacheKey(START_FEN, "engine", 1));
  const db = openDatabase(":memory:");
  try {
    const p = await pool(1, "analysis"); const result = await new Analyzer(p).analyze(START_FEN, { depth: 6 });
    const repository = cacheRepository(db, 2), cache = new AnalysisCache(repository);
    for (const key of ["a", "b", "c"]) repository.put(key, START_FEN, "engine", result);
    expect(db.query("SELECT key FROM analysis_cache ORDER BY key").all()).toEqual([{ key: "b" }, { key: "c" }]);
    expect(cache.get(START_FEN, "engine", 7, 3)).toBeNull();
    expect(cache.get(START_FEN, "engine", 6, 4)).toBeNull();
    expect(cache.get(START_FEN.replace("0 1", "99 1"), "engine", 6, 3)).toBeNull();
    expect(cache.get(START_FEN, "wrong", 6, 3)).toBeNull();
    expect(cache.get(START_FEN, "engine", 6, 1)?.lines).toHaveLength(1);
  } finally { db.close(); }
});

test("cache persists across database reopen and migrations reject unknown schema versions", () => {
  const dir = mkdtempSync(join(tmpdir(), "luna-cache-migration-")), path = join(dir, "app.db");
  try {
    const db = openDatabase(path);
    expect(db.query("SELECT value FROM meta WHERE key='schema_version'").get()).toEqual({ value: "5" });
    db.query("INSERT INTO analysis_cache VALUES ('key','fen','engine',18,3,'{}',0)").run(); db.close();
    const reopened = openDatabase(path);
    expect(reopened.query("SELECT key FROM analysis_cache").get()).toEqual({ key: "key" });
    reopened.query("UPDATE meta SET value='999' WHERE key='schema_version'").run(); reopened.close();
    expect(() => openDatabase(path)).toThrow("Unsupported database schema version");
  } finally { rmSync(dir, { recursive: true, force: true }); }
});
