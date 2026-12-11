import { afterEach, expect, test } from "bun:test";
import { chmodSync, existsSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { Maia } from "../../server/engine/maia";
import { UciProcess } from "../../server/engine/uci-process";
import { EnginePool } from "../../server/engine/pool";
import { Analyzer } from "../../server/engine/analyze";
import { loadConfig } from "../../server/config";
import { startServer } from "../../server";
import { Position } from "../../server/chess/position";
import { START_FEN } from "../../shared/constants";
import { humanLikeSchema } from "../../shared/schemas";

const fixture = new URL("../fixtures/fake-lc0.ts", import.meta.url).pathname;
const stockfish = new URL("../fixtures/fake-uci.ts", import.meta.url).pathname;
const recordedFen = "8/5pp1/3k2p1/1p6/pPB5/P4Kb1/5PP1/8 w - - 0 1";
const cleanups: (() => unknown | Promise<unknown>)[] = [];
afterEach(async () => { for (const close of cleanups.splice(0).reverse()) await close(); });
function setup(mode = "normal", ratings = [1100, 1500], timeout = 2000) {
  const dir = mkdtempSync(join(tmpdir(), "luna-maia-")); cleanups.push(() => rmSync(dir, { recursive: true, force: true }));
  const path = join(dir, "fake lc0"), log = join(dir, "commands.log");
  writeFileSync(path, `#!/bin/sh\nexec '${process.execPath}' '${fixture}' '${mode}' '${log}' "$@"\n`); chmodSync(path, 0o755);
  for (const rating of ratings) writeFileSync(join(dir, `maia-${rating}.pb.gz`), "test fixture only: fake lc0 never reads this file");
  const config = loadConfig({ NARRATOR_PROVIDER: "llama", LC0_PATH: path, MAIA_WEIGHTS_DIR: dir, STOCKFISH_PATH: join(dir, "missing-stockfish"), DB_PATH: join(dir, "app.db"), ENGINE_POOL_SIZE: "1", ENGINE_TIMEOUT_MS: String(timeout), NARRATOR_MODE: "template", LOG_LEVEL: "error" });
  return { config, dir, log };
}
async function maia(mode = "normal", timeout = 2000) {
  const env = setup(mode, [1100, 1500], timeout);
  const pool = new EnginePool([new UciProcess(process.execPath, { args: [stockfish, "evidence"] })]);
  await pool.start(); cleanups.push(() => pool.kill());
  const service = new Maia(env.config, new Analyzer(pool)); cleanups.push(() => service.close()); await service.start();
  return { ...env, service, pool };
}
const commands = (log: string) => existsSync(log) ? readFileSync(log, "utf8") : "";
async function until(test: () => boolean) { const end = performance.now() + 3000; while (!test()) { if (performance.now() > end) throw new Error("Fixture wait timed out"); await Bun.sleep(5); } }

test("recorded lc0 verbose transcript yields complete legal P policies and top-five <=100", async () => {
  const { service, log } = await maia("recorded");
  expect(service.health).toMatchObject({ available: true, ratings: [1100, 1500] });
  const policies = await service.policy(recordedFen, 1500);
  expect(policies).toHaveLength(15); expect(policies[0]).toMatchObject({ uci: "c4b5", san: "Bxb5", prob: 45.75 });
  const result = humanLikeSchema.parse(await service.humanMoves(recordedFen, 1500));
  expect(result.moves).toHaveLength(5); expect(result.moves.reduce((sum, m) => sum + m.prob, 0)).toBeLessThanOrEqual(100);
  expect(result.moves.map(m => m.prob)).toEqual([45.75, 29.65, 6.25, 2.99, 2.94]);
  expect(commands(log)).toContain("go nodes 1\n");
  expect(commands(log)).toContain('"--config="'); expect(commands(log)).toContain('"--policy-softmax-temp=1"');
  expect(commands(log)).toContain('"--noise-epsilon=0"'); expect(commands(log)).toContain('"--temperature=0"');
});
test("flags use the full policy, actual after-move search and mover-relative scores for both sides", async () => {
  const { service } = await maia();
  for (const fen of [START_FEN, Position.fromFen(START_FEN).play("e2e4").fen()]) {
    const result = await service.humanMoves(fen, 1500);
    expect(result.flags.includes("hard_to_find")).toBe(Position.fromFen(fen).turn === "w"); expect(result.flags).toContain("popular_mistake");
    if (Position.fromFen(fen).turn === "w") expect(result.moves.some(m => m.uci === result.engineBest?.uci)).toBe(false);
    expect(result.moves.every(move => Position.fromFen(fen).legalMoves().some(m => m.uci === move.uci && m.san === move.san))).toBe(true);
  }
});
test("rating switches reload the selected weights once, requests serialize, and policy cache is isolated", async () => {
  const { service, log } = await maia();
  const [first, second] = await Promise.all([service.policy(START_FEN, 1100), service.policy(START_FEN, 1500)]);
  expect(first).toEqual(second);
  const before = commands(log);
  first[0]!.prob = 0;
  expect((await service.policy(START_FEN, 1100))[0]!.prob).toBeGreaterThan(0);
  expect(commands(log)).toBe(before);
  expect(before.split("argv ").length - 1).toBe(3); // Startup 1500, requested 1100, then 1500.
  expect(before).toContain("maia-1100.pb.gz"); expect(before).toContain("maia-1500.pb.gz");
  expect(before.split("go nodes 1").length - 1).toBe(2);
});
test("strict FEN/rating validation rejects injection before UCI and terminals never search", async () => {
  const { service, log } = await maia(); const before = commands(log);
  await expect(service.policy(START_FEN + "\nquit", 1500)).rejects.toMatchObject({ code: "invalid_fen" });
  await expect(service.policy(START_FEN, 1200)).rejects.toMatchObject({ code: "bad_request" });
  await expect(service.policy(START_FEN, 1900)).rejects.toMatchObject({ code: "engine_unavailable" });
  expect(await service.humanMoves("7k/6Q1/6K1/8/8/8/8/8 b - - 0 1", 1500)).toEqual({ rating: 1500, moves: [], flags: [] });
  expect(commands(log)).toBe(before);
});
test("orthodox castling in verbose king-to-rook format maps to backend SAN/UCI", async () => {
  const { service } = await maia("castle");
  const policies = await service.policy("r3k2r/8/8/8/8/8/8/R3K2R w KQkq - 0 1", 1500);
  expect(policies).toContainEqual(expect.objectContaining({ uci: "e1g1", san: "O-O" }));
  expect(policies).toContainEqual(expect.objectContaining({ uci: "e1c1", san: "O-O-O" }));
});
for (const mode of ["partial", "malformed", "illegal", "total", "crash"]) {
  test(`${mode} policy fails closed and does not cache a misleading result`, async () => {
    const { service } = await maia(mode);
    await expect(service.policy(START_FEN, 1500)).rejects.toBeInstanceOf(Error);
    expect(service.health.available).toBe(false);
  });
}
for (const mode of ["old", "missing-option", "readyhang"]) {
  test(`${mode} startup leaves optional Maia unavailable`, async () => {
    const { service } = await maia(mode, 250);
    expect(service.health.available).toBe(false); expect(service.health.error).toBeTruthy();
  });
}
test("active abort sends stop and drains bestmove; queued cancellation never stops another search", async () => {
  const { service, log } = await maia("hang");
  const active = new AbortController(), queued = new AbortController();
  const first = service.policy(START_FEN, 1500, active.signal).catch(error => error);
  await until(() => commands(log).includes("go nodes 1"));
  const second = service.policy(START_FEN, 1100, queued.signal).catch(error => error);
  queued.abort(); expect(await second).toMatchObject({ code: "aborted" });
  expect(commands(log)).not.toContain("stop\n");
  const start = performance.now(); active.abort(); expect(await first).toMatchObject({ code: "aborted" });
  expect(performance.now() - start).toBeLessThan(500); expect(commands(log)).toContain("stop\n");
  expect(service.health.available).toBe(true);
});
test("an engine that ignores stop is killed within the grace period; shutdown settles active work", async () => {
  const { service, log } = await maia("ignorestop"); const controller = new AbortController();
  const first = service.policy(START_FEN, 1500, controller.signal).catch(error => error);
  await until(() => commands(log).includes("go nodes 1")); controller.abort();
  expect(await first).toMatchObject({ code: "aborted" }); expect(service.health.available).toBe(false);
  const second = service.policy(START_FEN, 1500).catch(error => error);
  await until(() => commands(log).split("go nodes 1").length === 3);
  await service.close(); expect(await second).toMatchObject({ code: "aborted" });
});
test("search watchdog rejects a stall without blocking optional service shutdown", async () => {
  const { service } = await maia("ignorestop", 250);
  await expect(service.policy(START_FEN, 1500)).rejects.toMatchObject({ code: "engine_timeout" });
  expect(service.health.available).toBe(false);
});

async function http(mode?: string) {
  const env = setup(mode);
  const sf = join(env.dir, "fake-stockfish"); writeFileSync(sf, `#!/bin/sh\nexec '${process.execPath}' '${stockfish}' evidence\n`); chmodSync(sf, 0o755);
  const config = mode ? env.config : loadConfig({ NARRATOR_PROVIDER: "llama", STOCKFISH_PATH: env.config.STOCKFISH_PATH, DB_PATH: env.config.DB_PATH, ENGINE_POOL_SIZE: "1", NARRATOR_MODE: "template", LOG_LEVEL: "error" });
  const app = await startServer({ ...config, ...(mode ? { STOCKFISH_PATH: sf } : {}), PORT: 0 }); cleanups.push(() => app.close()); return { ...app, log: env.log };
}
test("real HTTP without installed/configured lc0 reports unavailable and board still works", async () => {
  const { server } = await http(); const url = (path: string) => new URL(path, server.url);
  expect((await (await fetch(url("/api/health"))).json()).maia).toEqual({ available: false, ratings: [] });
  const response = await fetch(url(`/api/humanlike?${new URLSearchParams({ fen: START_FEN, rating: "1500" })}`));
  expect(response.status).toBe(503);
  expect((await fetch(url("/api/import/fen"), { method: "POST", body: JSON.stringify({ input: "startpos" }) })).status).toBe(200);
});
test("HTTP humanlike contracts, flags, request ids and optional human narration", async () => {
  const { server } = await http("normal"); const url = (path: string) => new URL(path, server.url);
  expect((await (await fetch(url("/api/health"))).json()).maia).toMatchObject({ available: true, ratings: [1100, 1500] });
  const get = (query: string) => fetch(url(`/api/humanlike?${query}`));
  const query = new URLSearchParams({ fen: START_FEN, rating: "1500" }).toString();
  const response = await get(query); expect(response.headers.get("x-request-id")).toBeTruthy();
  const result = humanLikeSchema.parse(await response.json());
  expect(result.engineBest?.san).toBe("a3"); expect(result.depth).toBe(18);
  expect(result.moves).toHaveLength(5); expect(result.flags).toEqual(["hard_to_find", "popular_mistake"]);
  expect((await get(query.replace("1500", "1200"))).status).toBe(400);
  expect((await get(query.replace("1500", "1900"))).status).toBe(503);
  expect((await get(query + "&unexpected=true")).status).toBe(400);
  expect((await get("fen=bad&rating=1500")).status).toBe(422);
  expect((await fetch(url("/api/humanlike"), { method: "POST" })).status).toBe(405);
  const narration = await fetch(url("/api/explain"), { method: "POST", body: JSON.stringify({ fen: START_FEN, type: "human_vs_engine", level: "beginner", rating: 1500 }) });
  const text = await narration.text(); expect(text).toContain("event: done"); expect(text).toContain("Maia assigns e4");
  expect(text).toContain('"type":"human_move"'); expect(text).toContain('"status":"verified"');
});

test("few-legal-move policies still return a probability sum <=100 without inventing extra rows", async () => {
  const { service } = await maia();
  for (const fen of ["7k/8/6K1/8/8/8/8/8 b - - 0 1", "7k/8/5K2/8/8/8/8/8 b - - 0 1"]) {
    const result = humanLikeSchema.parse(await service.humanMoves(fen, 1500));
    expect(result.moves).toHaveLength(Position.fromFen(fen).legalMoves().length);
    expect(result.moves.reduce((sum, move) => sum + move.prob, 0)).toBeLessThanOrEqual(100);
  }
});
test("disconnecting an actual humanlike HTTP request aborts lc0 and drains the old bestmove", async () => {
  const { server, maia, log } = await http("hang");
  const controller = new AbortController();
  const request = fetch(new URL(`/api/humanlike?${new URLSearchParams({ fen: START_FEN, rating: "1500" })}`, server.url), { signal: controller.signal }).catch(error => error);
  await until(() => commands(log).includes("go nodes 1"));
  controller.abort(); await request;
  await until(() => commands(log).includes("stop\n"));
  await Bun.sleep(40); expect(maia.health.available).toBe(true);
});


test("saved human rating supplies omitted HTTP comparison and verified narration defaults", async () => {
  const { server } = await http("normal"), url = (path: string) => new URL(path, server.url);
  const changed = await fetch(url("/api/settings"), { method: "PUT", body: JSON.stringify({ humanRating: 1100, depth: 10, multipv: 1 }) });
  expect(changed.status).toBe(200);
  expect(await (await fetch(url(`/api/humanlike?${new URLSearchParams({ fen: START_FEN })}`))).json()).toMatchObject({ rating: 1100 });
  const narration = await fetch(url("/api/explain"), { method: "POST", body: JSON.stringify({ fen: START_FEN, type: "human_vs_engine", level: "beginner" }) });
  const text = await narration.text(); expect(text).toContain("event: done"); expect(text).toContain('"rating":1100'); expect(text).toContain('"status":"verified"');
  // An explicit supported rating still overrides the saved preference.
  expect(await (await fetch(url(`/api/humanlike?${new URLSearchParams({ fen: START_FEN, rating: "1500" })}`))).json()).toMatchObject({ rating: 1500 });
});
