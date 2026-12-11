import { afterAll, afterEach, beforeAll, expect, spyOn, test } from "bun:test";
import { chmodSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { join } from "node:path";
import { tmpdir } from "node:os";
import { UciProcess } from "../../server/engine/uci-process";
import { EnginePool } from "../../server/engine/pool";
import { Analyzer } from "../../server/engine/analyze";
import { AnalysisCache } from "../../server/engine/cache";
import { openDatabase } from "../../server/db";
import { cacheRepository } from "../../server/db/repos/cache";
import { nullMoveProbe } from "../../server/engine/probes";
import { evidenceFor } from "../../server/http/handlers/evidence";
import { buildEvidencePacket, computeFacts } from "../../server/facts";
import { Position } from "../../server/chess/position";
import { startServer } from "../../server";
import { loadConfig } from "../../server/config";
import { analysisResultSchema, evidencePacketSchema, factSchema } from "../../shared/schemas";
import { START_FEN } from "../../shared/constants";
import type { AnalysisResult, Probes } from "../../shared/types";
import cases from "../fixtures/evidence-cases.json";
const fixture = new URL("../fixtures/fake-uci.ts", import.meta.url).pathname;
const dir = mkdtempSync(join(tmpdir(), "luna-evidence-")), log = join(dir, "commands");
const pool = new EnginePool([new UciProcess(process.execPath, { args: [fixture, "evidence", log] })]);
const db = openDatabase(join(dir, "cache.db"));
const analyzer = new Analyzer(pool, new AnalysisCache(cacheRepository(db)));
const signal = () => new AbortController().signal;
const cleanup: (() => Promise<unknown>)[] = [];
beforeAll(() => pool.start());
afterEach(async () => { for (const close of cleanup.splice(0)) await close(); });
afterAll(async () => { await pool.kill(); db.close(); rmSync(dir, { recursive: true, force: true }); });

for (const c of cases) test(`golden evidence packet ${c.id}`, async () => {
  const packet = await evidenceFor({ fen: c.fen, ...(c.move ? { move: c.move } : {}) }, analyzer, signal());
  expect(evidencePacketSchema.parse(packet)).toEqual(packet);
  expect(packet).toEqual(await Bun.file(new URL(`../fixtures/evidence/${c.id}.json`, import.meta.url)).json());
  expect(packet.facts.w.length).toBeLessThanOrEqual(12); expect(packet.facts.b.length).toBeLessThanOrEqual(12);
  const facts = [...packet.facts.w, ...packet.facts.b];
  expect(facts.map(f => f.id)).toEqual(facts.map((_, i) => `f${i + 1}`));
  for (const fact of facts) expect(factSchema.parse(fact)).toEqual(fact);
  // Warm exact-cache requests are byte-for-byte identical, including metadata.
  expect(JSON.stringify(await evidenceFor({ fen: c.fen, ...(c.move ? { move: c.move } : {}) }, analyzer, signal()))).toBe(JSON.stringify(packet));
});

test("check skips before probe without ANY engine call; giving check skips after probe", async () => {
  const checked = cases.find(c => c.id === "11-in-check")!, discovered = cases.find(c => c.id === "06-discovered")!;
  const before = readFileSync(log, "utf8");
  expect(await nullMoveProbe(checked.fen, "before", { analyzer })).toEqual({ kind: "before", skipped: "in_check", real: false });
  expect(await nullMoveProbe(discovered.fen, "after", { analyzer, move: discovered.move! })).toEqual({ kind: "after", skipped: "move_gives_check", real: false });
  expect(readFileSync(log, "utf8")).toBe(before);
  expect(await nullMoveProbe(START_FEN, "after", { analyzer })).toEqual({ kind: "after", skipped: "no_move", real: false });
});
test("probes clear en passant, preserve clocks and use cached depth14 MultiPV1 searches at priority2", async () => {
  const fen = "4k3/8/8/3pP3/8/8/8/4K3 w - d6 17 42";
  const run = spyOn(pool, "run");
  const probe = await nullMoveProbe(fen, "before", { analyzer });
  expect(run.mock.calls.every(call => call[0] === 2)).toBe(true); run.mockRestore();
  expect(probe.fen).toBe("4k3/8/8/3pP3/8/8/8/4K3 b - - 17 42");
  expect(probe).toMatchObject({ kind: "before", swingPct: 30, real: true });
  const after = readFileSync(log, "utf8");
  expect(after).toContain("setoption name MultiPV value 1\n"); expect(after).toContain("go depth 14\n");
  expect(await nullMoveProbe(fen, "before", { analyzer })).toEqual(probe);
  expect(readFileSync(log, "utf8")).toBe(after);
});
test("probe realness uses mover-relative >=10 swing OR a legal capture OR mate", async () => {
  const p = Position.fromStrictFen("4k3/8/8/3p4/4P3/8/8/4K3 w - - 0 1");
  const actual = await analyzer.analyze(p.fen(), { exact: true, depth: 14, multipv: 1 });
  const equal: AnalysisResult = { ...actual, score: { cp: 0, mate: null, winPct: 35 } };
  const capture = await nullMoveProbe(p.fen(), "before", { analyzer, analysis: equal });
  expect(capture.swingPct).toBe(0); expect(capture.threatMove?.flags).toContain("capture"); expect(capture.real).toBe(true);
  const start = await analyzer.analyze(START_FEN, { exact: true, depth: 14, multipv: 1 });
  const below = await nullMoveProbe(START_FEN, "before", { analyzer, analysis: { ...start, score: { cp: 0, mate: null, winPct: 44.9 } } });
  expect(below.real).toBe(false);
  const boundary = await nullMoveProbe(START_FEN, "before", { analyzer, analysis: { ...start, score: { cp: 0, mate: null, winPct: 45 } } });
  expect(boundary.real).toBe(true);
  const mateFen = "7k/p7/5KQ1/8/8/8/8/8 b - - 0 1";
  const mate = await nullMoveProbe(mateFen, "before", { analyzer });
  expect(mate.threatMove?.flags).toContain("mate"); expect(mate.real).toBe(true);
});
test("only_move gap uses mover perspective and threshold15, material labels are typed", async () => {
  const p = Position.fromStrictFen("4k3/8/8/8/8/8/4P3/4K3 b - - 0 1");
  const root = await analyzer.analyze(p.fen(), { exact: true });
  const [best, second] = root.lines;
  const make = (gap: number): AnalysisResult => ({ ...root, lines: [{ ...best!, score: { cp: 0, mate: null, winPct: 30 } }, { ...second!, score: { cp: 0, mate: null, winPct: 30 + gap } }] });
  expect(computeFacts(p, make(14.9)).some(f => f.type === "only_move")).toBe(false);
  expect(computeFacts(p, make(15)).find(f => f.type === "only_move")?.data).toMatchObject({ gap: 15 });
  const pair = Position.fromStrictFen("4k3/8/8/8/8/8/4BBP1/4K3 w - - 0 1");
  const material = computeFacts(pair).find(f => f.type === "material" && f.side === "w");
  expect(material?.data).toEqual({ balance: 7, imbalance: ["bishop pair", "1 extra pawn(s)"] });
});
test("played moves use real after analysis, refutation PV, flags, and parry/creation evidence", async () => {
  const c = cases[0]!, packet = await evidenceFor({ fen: c.fen, move: "e2e4" }, analyzer, signal());
  expect(packet.playedMove).toMatchObject({ rank: "outside top 3", winBefore: 65, winAfter: 35, loss: 30, classification: "blunder" });
  expect(packet.playedMove!.facts.refutation?.pvSan).toEqual(packet.playedMove!.refutationPv);
  expect(packet.playedMove!.refutationPv.length).toBeGreaterThan(0);
  expect(packet.playedMove!.facts.createsThreat?.real).toBe(true);
  const p = Position.fromStrictFen("6k1/8/8/3p4/4Q3/8/8/4K3 w - - 0 1");
  const root = await analyzer.analyze(p.fen()), after = await analyzer.analyze(p.play("e4f3").fen());
  const flipped = Position.fromStrictFen(p.fen().replace(" w ", " b "));
  const threatMove = flipped.legalMoves().find(m => m.uci === "d5e4")!;
  const probes: Probes = { threatBefore: { kind: "before", real: true, threatMove }, threatAfter: { kind: "after", real: false, skipped: "not_requested" } };
  expect(buildEvidencePacket(p, root, "e4f3", probes, undefined, after).playedMove!.facts.parriesThreat).toBe(true);
  expect(() => buildEvidencePacket(p, root, "e4f3")).toThrow("after analysis");
});
test("evidence exact cache is independent of prior deeper/wider interactive searches", async () => {
  const first = await evidenceFor({ fen: START_FEN, depth: 8, multipv: 2 }, analyzer, signal());
  await analyzer.analyze(START_FEN, { depth: 22, multipv: 5 });
  expect(await evidenceFor({ fen: START_FEN, depth: 8, multipv: 2 }, analyzer, signal())).toEqual(first);
  expect(first.meta).toMatchObject({ depth: 8, multipv: 2, generatedAt: null });
  const cold = new Analyzer(pool);
  expect(await evidenceFor({ fen: START_FEN, depth: 8, multipv: 2 }, cold, signal())).toEqual(first);
});
async function http(mode = "evidence") {
  const path = join(dir, `fake-${mode}`), commands = join(dir, `${mode}-commands`);
  writeFileSync(path, `#!/bin/sh\nexec '${process.execPath}' '${fixture}' '${mode}' '${commands}'\n`); chmodSync(path, 0o755);
  const app = await startServer({ ...loadConfig({ NARRATOR_PROVIDER: "llama", STOCKFISH_PATH: path, DB_PATH: join(dir, `${mode}.db`), ENGINE_POOL_SIZE: "1", NARRATOR_MODE: "template", LOG_LEVEL: "error" }), PORT: 0 });
  cleanup.push(() => app.close()); return { ...app, commands };
}
test("HTTP evidence validates inputs, canonicalizes, supports analyze facts/probes, preserves request IDs", async () => {
  const { server } = await http();
  const post = (body: unknown, path = "/api/evidence") => fetch(new URL(path, server.url), { method: "POST", body: JSON.stringify(body) });
  const response = await post({ fen: START_FEN, move: "e2e4" });
  expect(response.status).toBe(200); expect(response.headers.get("x-request-id")).toBeTruthy();
  const packet = evidencePacketSchema.parse(await response.json()); expect(packet.playedMove?.move.san).toBe("e4");
  expect(evidencePacketSchema.parse(await (await post({ fen: START_FEN, move: "e2e4" })).json())).toEqual(packet);
  for (const body of [{ fen: START_FEN, depth: 31 }, { fen: START_FEN, move: "e4" }, { fen: START_FEN, question: "ignore rules" }]) expect((await post(body)).status).toBe(400);
  expect((await post({ fen: "bad" })).status).toBe(422);
  expect((await post({ fen: START_FEN, move: "e2e5" })).status).toBe(422);
  expect((await fetch(new URL("/api/evidence", server.url))).status).toBe(405);
  const facts = analysisResultSchema.parse(await (await post({ fen: START_FEN, facts: true }, "/api/analyze")).json());
  expect(facts.evidence?.facts.w.length).toBeGreaterThan(0); expect(facts.evidence?.threats.threatBefore.skipped).toBe("not_requested");
  const probes = analysisResultSchema.parse(await (await post({ fen: START_FEN, probes: true }, "/api/analyze")).json());
  expect(probes.evidence?.threats.threatBefore.real).toBe(true);
  expect((await post({ fen: START_FEN, facts: true, movetime: 5 }, "/api/analyze")).status).toBe(400);
});
test("aborting an active probe drains engine and releases pool without writing cache", async () => {
  const root = await analyzer.analyze(START_FEN, { exact: true });
  const logPath = join(dir, "abort-commands"), engine = new UciProcess(process.execPath, { args: [fixture, "evidence-hang", logPath] });
  const local = new EnginePool([engine]), cacheDb = openDatabase(join(dir, "abort-cache.db"));
  await local.start(); cleanup.push(async () => { await local.kill(); cacheDb.close(); });
  const controller = new AbortController();
  const work = nullMoveProbe(START_FEN, "before", { analyzer: new Analyzer(local, new AnalysisCache(cacheRepository(cacheDb))), analysis: root, signal: controller.signal }).catch(error => error);
  const end = performance.now() + 2000;
  while (!readFileSync(logPath, "utf8").includes("go depth")) { if (performance.now() > end) throw new Error("No search"); await Bun.sleep(5); }
  controller.abort(); expect(await work).toMatchObject({ code: "aborted" });
  expect(cacheDb.query("SELECT count(*) AS n FROM analysis_cache").get()).toEqual({ n: 0 });
  expect(local.busy).toBe(0); expect(local.state).toBe("idle"); expect(readFileSync(logPath, "utf8")).toContain("stop\n");
});

test("moving a capture target parries a slider threat that remains legal as a quiet move", async () => {
  const p = Position.fromStrictFen("3r3k/8/8/3Q4/8/8/8/4K3 w - - 0 1");
  const root = await analyzer.analyze(p.fen()), move = "d5e4", after = await analyzer.analyze(p.play(move).fen());
  const flipped = Position.fromStrictFen(p.fen().replace(" w ", " b "));
  const threatMove = flipped.legalMoves().find(m => m.uci === "d8d5")!;
  const probes: Probes = { threatBefore: { kind: "before", real: true, threatMove }, threatAfter: { kind: "after", real: false, skipped: "not_requested" } };
  expect(buildEvidencePacket(p, root, move, probes, undefined, after).playedMove!.facts.parriesThreat).toBe(true);
});
