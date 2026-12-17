import { afterEach, expect, test } from "bun:test";
import { mkdtempSync, readFileSync, rmSync, existsSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { UciProcess } from "../../server/engine/uci-process";
import type { InfoRecord } from "../../shared/types";

const fen = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1";
const fixture = new URL("../fixtures/fake-uci.ts", import.meta.url).pathname;
const engines: UciProcess[] = [], dirs: string[] = [];
function makeEngine(mode = "normal", options: { timeoutMs?: number; handshakeTimeoutMs?: number } = {}) {
  const dir = mkdtempSync(join(tmpdir(), "talking-stockfish-"));
  dirs.push(dir);
  const log = join(dir, "commands.log"), marker = join(dir, "marker");
  const engine = new UciProcess(process.execPath, { args: [fixture, mode, log, marker], ...options });
  engines.push(engine);
  return { engine, log, marker };
}
async function until(predicate: () => boolean) {
  const deadline = Date.now() + 2000;
  while (!predicate()) {
    if (Date.now() > deadline) throw new Error("Timed out waiting for fixture");
    await Bun.sleep(5);
  }
}
const commands = (path: string) => existsSync(path) ? readFileSync(path, "utf8") : "";
afterEach(async () => {
  await Promise.all(engines.splice(0).map(engine => engine.kill()));
  for (const dir of dirs.splice(0)) rmSync(dir, { recursive: true, force: true });
});

test("handshake handles chunked CRLF, sets options and searches with canonical FEN", async () => {
  const { engine, log } = makeEngine();
  await engine.start();
  expect(engine.state).toBe("idle");
  expect(engine.name).toBe("Fake Stockfish 17.1");
  expect(engine.optionNames.has("UCI_ShowWDL")).toBe(true);
  const infos: InfoRecord[] = [];
  expect(await engine.search(fen, { depth: 4, fresh: true, multipv: 2 }, info => infos.push(info))).toEqual({ bestmove: "e2e4", ponder: "e7e5" });
  expect(infos[0]?.wdl).toEqual([411, 520, 69]);
  expect(commands(log)).toContain("uci\nsetoption name Threads value 1\nsetoption name Hash value 64\nsetoption name UCI_ShowWDL value true\nisready\nucinewgame\nisready\nsetoption name MultiPV value 2\nposition fen " + fen + "\ngo depth 4\n");
  await engine.search(fen, { movetime: 5 });
  expect(commands(log)).toContain("go movetime 5\n");
});
test("one search at a time; explicit stop drains before reuse", async () => {
  const { engine, log } = makeEngine("waitstop");
  await engine.start();
  const first = engine.search(fen, { depth: 4 });
  await until(() => commands(log).includes("go depth"));
  await expect(engine.search(fen, { depth: 4 })).rejects.toMatchObject({ code: "bad_request" });
  const stopping = engine.stop();
  expect(engine.state).toBe("stopping");
  await Promise.all([stopping, expect(first).resolves.toEqual({ bestmove: "e2e4" })]);
  expect(engine.state).toBe("idle");
  const second = engine.search(fen, { depth: 4 });
  await until(() => commands(log).split("go depth").length === 3);
  await engine.stop();
  expect(await second).toEqual({ bestmove: "d2d4" });
});
test("abort sends stop and rejects only after bestmove has drained", async () => {
  const { engine, log } = makeEngine("waitstop");
  await engine.start();
  const controller = new AbortController();
  const search = engine.search(fen, { depth: 4 }, undefined, controller.signal);
  const rejected = search.catch(error => error);
  await until(() => commands(log).includes("go depth"));
  controller.abort();
  expect(engine.state).toBe("stopping");
  expect(await rejected).toMatchObject({ code: "aborted" });
  expect(commands(log)).toContain("stop\n");
  expect(engine.state).toBe("idle");
});
test("abort before go during fresh readiness emits no stale search", async () => {
  const { engine, log } = makeEngine();
  await engine.start();
  const controller = new AbortController();
  const search = engine.search(fen, { depth: 4, fresh: true }, undefined, controller.signal);
  controller.abort();
  await expect(search).rejects.toMatchObject({ code: "aborted" });
  expect(engine.state).toBe("idle");
  expect(commands(log)).not.toContain("go depth");
});
test("reject injected or illegal FEN and invalid go before writing commands", async () => {
  const { engine, log } = makeEngine();
  await engine.start();
  const before = commands(log);
  for (const text of [fen + "\nquit", "bad fen", "8/8/8/8/8/8/8/8 w - - 0 1"]) await expect(engine.search(text, { depth: 4 })).rejects.toMatchObject({ code: "invalid_fen" });
  for (const depth of [0, 31, NaN]) await expect(engine.search(fen, { depth })).rejects.toMatchObject({ code: "bad_request" });
  await expect(engine.search(fen, { depth: 4, multipv: 6 })).rejects.toMatchObject({ code: "bad_request" });
  const controller = new AbortController(); controller.abort();
  await expect(engine.search(fen, { depth: 4 }, undefined, controller.signal)).rejects.toMatchObject({ code: "aborted" });
  expect(commands(log)).toBe(before);
});
test("watchdog kills a hung search, fails it, and respawns", async () => {
  const { engine } = makeEngine("timeout", { timeoutMs: 40 });
  await engine.start();
  await expect(engine.search(fen, { depth: 4 })).rejects.toMatchObject({ code: "engine_timeout" });
  expect(engine.state).toBe("dead");
  await engine.start();
  expect(engine.state).toBe("idle");
});
test("crash rejects in-flight work and a subsequent request waits for recovery", async () => {
  const { engine } = makeEngine("crash-once");
  await engine.start();
  await expect(engine.search(fen, { depth: 4 })).rejects.toMatchObject({ code: "engine_crashed" });
  expect(await engine.search(fen, { depth: 4 })).toMatchObject({ bestmove: "e2e4" });
});
test("bounded restart attempts give up with engine_unavailable", async () => {
  const { engine } = makeEngine("restart-fail", { handshakeTimeoutMs: 40 });
  await engine.start();
  await expect(engine.search(fen, { depth: 4 })).rejects.toMatchObject({ code: "engine_crashed" });
  await expect(engine.search(fen, { depth: 4 })).rejects.toMatchObject({ code: "engine_unavailable" });
  expect(engine.state).toBe("dead");
}, 12000);
for (const mode of ["handshakehang", "readyhang", "exit-start"]) {
  test(`failed startup is bounded: ${mode}`, async () => {
    const { engine } = makeEngine(mode, { handshakeTimeoutMs: 40 });
    await expect(engine.start()).rejects.toMatchObject({ code: mode === "exit-start" ? "engine_crashed" : "engine_timeout" });
    expect(engine.state).toBe("dead");
  });
}
test("kill cancels active work and is idempotent", async () => {
  const { engine } = makeEngine("timeout");
  await engine.start();
  const search = engine.search(fen, { depth: 4 });
  const rejected = search.catch(error => error);
  await engine.kill();
  expect(await rejected).toMatchObject({ code: "aborted" });
  await engine.kill();
  expect(engine.state).toBe("dead");
  await expect(engine.start()).rejects.toMatchObject({ code: "engine_unavailable" });
});

test("prep depth search can exceed regular timeout and still cancels and drains", async () => {
  const { engine, log } = makeEngine("waitstop", { timeoutMs: 40 });
  await engine.start();
  const controller = new AbortController();
  const result = engine.search(fen, { depth: 30, timeoutMs: 0 }, undefined, controller.signal).catch(error => error);
  await until(() => commands(log).includes("go depth 30"));
  await Bun.sleep(70); expect(engine.state).toBe("searching");
  controller.abort(); expect(await result).toMatchObject({ code: "aborted" });
  expect(engine.state).toBe("idle"); expect(commands(log)).toContain("stop\n");
});

test("prep node caps reach UCI and invalid caps are rejected before writing", async () => {
  const { engine, log } = makeEngine(); await engine.start();
  await engine.search(fen, { depth: 8, nodes: 1000 }); expect(commands(log)).toContain("go depth 8 nodes 1000\n");
  const before = commands(log); await expect(engine.search(fen, { depth: 8, nodes: 0 })).rejects.toMatchObject({ code: "bad_request" }); expect(commands(log)).toBe(before);
});
