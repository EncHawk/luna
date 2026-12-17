import { afterEach, expect, spyOn, test } from "bun:test";
import { chmodSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { startServer } from "../../server";
import { loadConfig } from "../../server/config";
import { openDatabase } from "../../server/db";
import { cardsRepository } from "../../server/db/repos/cards";
import { cardsFromReview } from "../../server/training/deck";
import { SocraticRounds } from "../../server/training/socratic";
import { UciProcess } from "../../server/engine/uci-process";
import { EnginePool } from "../../server/engine/pool";
import { Analyzer } from "../../server/engine/analyze";
import { AppError } from "../../shared/errors";
import { START_FEN } from "../../shared/constants";
import { guessResultSchema, socraticHintSchema, socraticRoundSchema } from "../../shared/schemas";
import { readSse } from "../../web/api/stream";
import { reviewFixture } from "../fixtures/deck";
const cleanup: (() => unknown | Promise<unknown>)[] = [];
afterEach(async () => { for (const close of cleanup.splice(0).reverse()) await close(); });
function directory() { const dir = mkdtempSync(join(tmpdir(), "luna-socratic-")); cleanup.push(() => rmSync(dir, { recursive: true, force: true })); return dir; }
async function launch(mode = "evidence-socratic", missingModel = false) {
  const dir = directory(), path = join(dir, "app.db"), executable = join(dir, "fake-stockfish"), commands = join(dir, "commands");
  const fixture = new URL("../fixtures/fake-uci.ts", import.meta.url).pathname;
  writeFileSync(executable, `#!/bin/sh\nexec '${process.execPath}' '${fixture}' '${mode}' '${commands}'\n`); chmodSync(executable, 0o755);
  const db = openDatabase(path), review = reviewFixture(db); cardsRepository(db).add(cardsFromReview(review)); db.close();
  const app = await startServer({ ...loadConfig({ NARRATOR_PROVIDER: "llama", STOCKFISH_PATH: executable, ENGINE_POOL_SIZE: "1", ENGINE_TIMEOUT_MS: "2000", NARRATOR_MODE: missingModel ? "model" : "template", NARRATOR_MODEL_PATH: join(dir, "missing.gguf"), DB_PATH: path, LOG_LEVEL: "error" }), PORT: 0 }); cleanup.push(() => app.close());
  const post = (route: string, body: unknown, signal?: AbortSignal) => fetch(new URL(`/api/socratic/${route}`, app.server.url), { method: "POST", body: JSON.stringify(body), ...(signal ? { signal } : {}) });
  const start = async (fen = START_FEN) => socraticRoundSchema.parse(await (await post("start", { source: "board", fen })).json());
  return { ...app, dir, path, review, commands, post, start };
}
async function events(response: Response) { const all = []; for await (const e of readSse(response)) all.push({ event: e.event, data: JSON.parse(e.data) }); return all; }
for (const hintsUsed of [0, 1, 2, 3]) test(`HTTP round: server-owned ${hintsUsed}-hint cap and checked template reveal`, async () => {
  const app = await launch(), round = await app.start();
  const before = readFileSync(app.commands, "utf8");
  expect(before).not.toContain("go depth");
  expect(Object.keys(round)).toEqual(["handleId", "position", "hintsUsed", "scoreCap"]);
  expect((await app.post("explain", { handleId: round.handleId, level: "beginner" })).status).toBe(400);
  for (let i = 1; i <= hintsUsed; i++) {
    const response = await app.post("hint", { handleId: round.handleId }); expect(response.headers.get("x-request-id")).toBeTruthy();
    const hint = socraticHintSchema.parse(await response.json()); expect(hint.level).toBe(i); expect(hint.scoreCap).toBe([90, 70, 50][i - 1]!);
    expect(JSON.stringify(hint)).not.toContain("a3"); expect(JSON.stringify(hint)).not.toContain("a2a3");
    expect(hint.highlight).toEqual(i === 2 ? ["a2"] : []);
  }
  const response = await app.post("guess", { handleId: round.handleId, move: "a2a3" }); expect(response.status).toBe(200);
  const result = guessResultSchema.parse(await response.json());
  expect(result).toMatchObject({ rank: 1, accepted: true, loss: 0, score: [100, 90, 70, 50][hintsUsed], hintsUsed, classification: "best", explainRequest: { type: "why_best", depth: 18, multipv: 5 } });
  expect((await app.post("hint", { handleId: round.handleId })).status).toBe(400);
  expect((await app.post("guess", { handleId: round.handleId, move: "a2a4" })).status).toBe(400);
  const searches = readFileSync(app.commands, "utf8");
  expect(searches).toContain("setoption name MultiPV value 5"); expect(searches).toContain("go depth 18");
  expect(guessResultSchema.parse(await (await app.post("guess", { handleId: round.handleId, move: "a2a3" })).json())).toEqual(result);
  expect(readFileSync(app.commands, "utf8")).toBe(searches);
  await app.engine.kill();
  for (const level of ["beginner", "intermediate", "advanced"]) {
    const stream = await app.post("explain", { handleId: round.handleId, level });
    expect(stream.headers.get("content-type")).toBe("text/event-stream");
    const all = await events(stream), claims = all.find(e => e.event === "claims")!.data.claims;
    expect(claims.length).toBeGreaterThan(0); expect(claims.every((c: { status: string }) => c.status === "verified")).toBe(true);
    expect(all.at(-1)).toMatchObject({ event: "done", data: { mode: "template" } });
    expect(all.filter(e => e.event === "token").map(e => e.data.text).join("")).toBe(all.at(-1)!.data.text);
  }
  expect(readFileSync(app.commands, "utf8")).toBe(searches);
});
test("acceptance boundary, outside-top-five guesses and Black-relative scores", async () => {
  const app = await launch();
  for (const [move, rank, loss, accepted, score] of [["a2a4", 2, 2, true, 91], ["b1a3", 3, 2.1, false, 91], ["e2e4", null, 30, false, 25]] as const) {
    const round = await app.start(), result = guessResultSchema.parse(await (await app.post("guess", { handleId: round.handleId, move })).json());
    expect(result.rank).toBe(rank); expect(result.loss).toBeCloseTo(loss, 8); expect(result.accepted).toBe(accepted); expect(result.score).toBe(score);
    expect(result.explainRequest.type).toBe(accepted ? "why_best" : "why_mistake");
  }
  const black = await app.start("rnbqkbnr/pppppppp/8/8/4P3/8/PPPP1PPP/RNBQKBNR b KQkq - 0 1");
  const result = guessResultSchema.parse(await (await app.post("guess", { handleId: black.handleId, move: "a7a6" })).json());
  expect(result).toMatchObject({ rank: 2, loss: 2, accepted: true, score: 91 });
});
test("wrong guess reveals refutation through missing-model template fallback", async () => {
  const app = await launch("evidence-socratic", true), round = await app.start();
  const result = guessResultSchema.parse(await (await app.post("guess", { handleId: round.handleId, move: "e2e4" })).json());
  expect(result).toMatchObject({ rank: null, classification: "blunder", accepted: false, score: 25, explainRequest: { type: "why_mistake" } });
  const all = await events(await app.post("explain", { handleId: round.handleId, level: "advanced" }));
  expect(all.at(-1)).toMatchObject({ event: "done", data: { mode: "template" } });
  expect(all.find(e => e.event === "claims")!.data.claims.some((c: { type: string; status: string }) => c.type === "refutes" && c.status === "verified")).toBe(true);
});
test("review mistakes and due cards supply positions without scheduling mutations", async () => {
  const app = await launch();
  const byReview = socraticRoundSchema.parse(await (await app.post("start", { source: "review", reviewId: app.review.id, ply: app.review.plies[0]!.ply })).json());
  expect(byReview.position.fen).toBe(app.review.plies[0]!.fenBefore);
  const db = openDatabase(app.path), cards = cardsRepository(db), due = cards.due(100), stats = cards.stats();
  const byCard = socraticRoundSchema.parse(await (await app.post("start", { source: "card", cardId: due[0]!.id })).json());
  expect(byCard.position.fen).toBe(due[0]!.fen);
  expect(cards.stats()).toEqual(stats); expect(db.query("SELECT COUNT(*) AS n FROM card_log").get()).toEqual({ n: 0 }); db.close();
  expect((await app.post("start", { source: "card", cardId: "unknown" })).status).toBe(404);
  expect((await app.post("start", { source: "review", reviewId: "unknown" })).status).toBe(404);
});
test("HTTP rejects illegal guesses, terminal positions, malformed handles and score/packet overrides", async () => {
  const app = await launch(), round = await app.start();
  for (const [route, body, status] of [
    ["start", { source: "board", fen: "bad" }, 422], ["start", { source: "board", fen: "7k/6Q1/6K1/8/8/8/8/8 b - - 0 1" }, 400],
    ["hint", { handleId: "bad" }, 400], ["hint", { handleId: crypto.randomUUID() }, 404], ["hint", { handleId: round.handleId, level: 3 }, 400],
    ["guess", { handleId: round.handleId, move: "e2e5" }, 422], ["guess", { handleId: round.handleId, move: "e2e4", hintsUsed: 0 }, 400],
    ["explain", { handleId: round.handleId, level: "beginner", packet: {} }, 400],
  ] as const) expect((await app.post(route, body)).status).toBe(status);
  const hint = socraticHintSchema.parse(await (await app.post("hint", { handleId: round.handleId })).json()); expect(hint.level).toBe(1);
  const method = await fetch(new URL("/api/socratic/start", app.server.url)); expect(method.status).toBe(405);
});
test("hint failures and cancellation never consume a hint; concurrent hint/guess requests cannot reset caps", async () => {
  const dir = directory(), pool = new EnginePool([new UciProcess(process.execPath, { args: [new URL("../fixtures/fake-uci.ts", import.meta.url).pathname, "evidence-socratic", join(dir, "commands")] })]);
  await pool.start(); cleanup.push(() => pool.kill()); const analyzer = new Analyzer(pool), rounds = new SocraticRounds(analyzer), round = rounds.startSocratic(START_FEN);
  const fail = spyOn(analyzer, "analyze").mockRejectedValueOnce(new AppError("engine_timeout", "fixture timeout"));
  await expect(rounds.nextHint(round.handleId, new AbortController().signal)).rejects.toThrow("timeout"); fail.mockRestore();
  const controller = new AbortController(); controller.abort(); await expect(rounds.nextHint(round.handleId, controller.signal)).rejects.toBeDefined();
  const first = rounds.nextHint(round.handleId, new AbortController().signal);
  await expect(rounds.scoreGuess(round.handleId, "a2a3", new AbortController().signal)).rejects.toThrow("in progress");
  expect((await first).level).toBe(1);
  for (const level of [2, 3]) expect((await rounds.nextHint(round.handleId, new AbortController().signal)).level).toBe(level);
  await expect(rounds.nextHint(round.handleId, new AbortController().signal)).rejects.toThrow("three hints");
  expect((await rounds.scoreGuess(round.handleId, "a2a3", new AbortController().signal)).score).toBe(50);
});
test("HTTP abort drains a pending analysis and exposes no reveal", async () => {
  const app = await launch("evidence-hang"), round = await app.start(), controller = new AbortController();
  const pending = app.post("hint", { handleId: round.handleId }, controller.signal);
  for (let i = 0; i < 100 && !app.engine.busy; i++) await Bun.sleep(5);
  expect(app.engine.busy).toBe(1); controller.abort(); await expect(pending).rejects.toBeDefined();
  for (let i = 0; i < 100 && app.engine.busy; i++) await Bun.sleep(5);
  expect(app.engine.busy).toBe(0);
  expect((await app.post("explain", { handleId: round.handleId, level: "beginner" })).status).toBe(400);
});

test("the first legal confirmed guess stays locked across a scoring failure", async () => {
  const pool = new EnginePool([new UciProcess(process.execPath, { args: [new URL("../fixtures/fake-uci.ts", import.meta.url).pathname, "evidence-socratic"] })]);
  await pool.start(); cleanup.push(() => pool.kill()); const analyzer = new Analyzer(pool), rounds = new SocraticRounds(analyzer), round = rounds.startSocratic(START_FEN);
  const fail = spyOn(analyzer, "analyze").mockRejectedValueOnce(new AppError("engine_timeout", "fixture timeout"));
  await expect(rounds.scoreGuess(round.handleId, "a2a3", new AbortController().signal)).rejects.toThrow("timeout"); fail.mockRestore();
  await expect(rounds.nextHint(round.handleId, new AbortController().signal)).rejects.toThrow("confirmed");
  await expect(rounds.scoreGuess(round.handleId, "e2e4", new AbortController().signal)).rejects.toThrow("locked");
  expect((await rounds.scoreGuess(round.handleId, "a2a3", new AbortController().signal)).score).toBe(100);
});

for (const scenario of ["normal", "unsupported"]) test(`Socratic reveal through fake llama-server: ${scenario}`, async () => {
  const { createRoutes } = await import("../../server/http/routes");
  const { createLogger } = await import("../../server/log");
  const { LlamaServer } = await import("../../server/narrator/llama-server");
  const { Narrator } = await import("../../server/narrator/explain");
  const { verificationContext } = await import("../../server/facts/narration");
  const dir = directory(), binary = join(dir, "llama"), weights = join(dir, "fake.gguf"), requests = join(dir, "requests");
  writeFileSync(binary, `#!/bin/sh\nexec '${process.execPath}' '${new URL("../fixtures/fake-llama.ts", import.meta.url).pathname}' --scenario '${scenario}' --log '${join(dir, "llama-args")}' --requests '${requests}' "$@"\n`); chmodSync(binary, 0o755); writeFileSync(weights, "fake-weight-bytes");
  const config = loadConfig({ NARRATOR_PROVIDER: "llama", NARRATOR_MODE: "model", LLAMA_SERVER_PATH: binary, NARRATOR_MODEL_PATH: weights, ENGINE_POOL_SIZE: "1", LOG_LEVEL: "error" });
  const runtime = new LlamaServer(config, { manifest: async () => [{ name: "fake", file: "fake.gguf", sizeBytes: 17, sha256: new Bun.CryptoHasher("sha256").update("fake-weight-bytes").digest("hex"), quantization: "test", license: "test", minLlamaCpp: "b8110", promptVersion: "narrator.v1", url: `https://huggingface.co/test/test/resolve/${"a".repeat(40)}/fake.gguf` }], freeMemory: () => 100000, loadTimeoutMs: 2000 }); cleanup.push(() => runtime.close());
  const pool = new EnginePool([new UciProcess(process.execPath, { args: [new URL("../fixtures/fake-uci.ts", import.meta.url).pathname, "evidence-socratic"] })]); cleanup.push(() => pool.kill()); await pool.start();
  const analyzer = new Analyzer(pool), narrator = new Narrator(config, runtime, verificationContext);
  const call = spyOn(narrator, "explain"); cleanup.push(() => call.mockRestore());
  const server = Bun.serve({ hostname: "127.0.0.1", port: 0, routes: createRoutes(config, pool, null, createLogger("error"), analyzer, undefined, null, narrator), fetch: () => new Response("Not found", { status: 404 }) }); cleanup.push(() => server.stop(true));
  const post = (route: string, body: unknown) => fetch(new URL(`/api/socratic/${route}`, server.url), { method: "POST", body: JSON.stringify(body) });
  const { handleId } = socraticRoundSchema.parse(await (await post("start", { source: "board", fen: START_FEN })).json());
  await post("hint", { handleId }); expect(await Bun.file(requests).exists()).toBe(false); expect(runtime.state).toBe("idle");
  await post("guess", { handleId, move: scenario === "normal" ? "e2e4" : "a2a3" }); expect(await Bun.file(requests).exists()).toBe(false);
  await pool.kill(); const all = await events(await post("explain", { handleId, level: "intermediate" }));
  expect(all.at(-1)).toMatchObject({ event: "done", data: { mode: scenario === "normal" ? "model" : "template" } });
  const [packet, input] = call.mock.calls[0]!;
  expect(input.type).toBe(scenario === "normal" ? "why_mistake" : "why_best");
  const claims = all.find(e => e.event === "claims")!.data.claims;
  for (const claim of claims) if (claim.status === "verified") expect(verificationContext(packet).verify(claim)).not.toBeNull();
  const prompts = await Bun.file(requests).text(); expect(prompts).toContain("narrator.concept-selection.v2"); expect(prompts).toContain(START_FEN);
  expect(all.filter(e => e.event === "token").map(e => e.data.text).join("")).not.toContain("h6");
});
