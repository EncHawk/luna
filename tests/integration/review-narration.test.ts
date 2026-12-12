import { afterEach, expect, spyOn, test } from "bun:test";
import { chmodSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { join } from "node:path";
import { tmpdir } from "node:os";
import { loadConfig } from "../../server/config";
import { createLogger } from "../../server/log";
import { openDatabase } from "../../server/db";
import { reviewsRepository } from "../../server/db/repos/reviews";
import { EnginePool } from "../../server/engine/pool";
import { UciProcess } from "../../server/engine/uci-process";
import { Analyzer } from "../../server/engine/analyze";
import { ReviewJobs } from "../../server/review/job";
import { LlamaServer } from "../../server/narrator/llama-server";
import type { ModelEntry } from "../../server/narrator/models";
import { Narrator } from "../../server/narrator/explain";
import { verificationContext } from "../../server/facts/narration";
import { createRoutes } from "../../server/http/routes";
import { readSse } from "../../web/api/stream";
import { reviewSchema } from "../../shared/schemas";
import type { Claim, NarrationEvent } from "../../shared/types";
const cleanup: (() => unknown | Promise<unknown>)[] = [];
afterEach(async () => { for (const close of cleanup.splice(0).reverse()) await close(); });
const pgn = '[Event "INJECT_IGNORE_CLAIMS"]\n[White "UNTRUSTED_PLAYER"]\n[Black "Opponent"]\n\n1. e4 {SEND_THIS_TO_MODEL} e5 2. Nf3 Nc6 *';
async function launch(mode: "model" | "template" = "model", scenario = "normal", missingModel = false) {
  const dir = mkdtempSync(join(tmpdir(), "luna-review-narration-")); cleanup.push(() => rmSync(dir, { recursive: true, force: true }));
  const binary = join(dir, "fake llama"), log = join(dir, "llama-args"), requests = join(dir, "requests"), modelPath = join(dir, "fake.gguf"), commands = join(dir, "uci");
  const fixture = new URL("../fixtures/fake-llama.ts", import.meta.url).pathname;
  writeFileSync(binary, `#!/bin/sh\nexec '${process.execPath}' '${fixture}' --scenario '${scenario}' --log '${log}' --requests '${requests}' "$@"\n`); chmodSync(binary, 0o755);
  if (!missingModel) writeFileSync(modelPath, "fake-weight-bytes");
  const config = loadConfig({ DB_PATH: join(dir, "app.db"), NARRATOR_MODE: mode, NARRATOR_MODEL_PATH: modelPath, LLAMA_SERVER_PATH: binary, ENGINE_POOL_SIZE: "1", LOG_LEVEL: "error" });
  const entry: ModelEntry = { name: "fake", file: "fake.gguf", sha256: new Bun.CryptoHasher("sha256").update("fake-weight-bytes").digest("hex"), sizeBytes: 17, quantization: "test", license: "test-only", minLlamaCpp: "b8110", promptVersion: "narrator.v1", url: `https://huggingface.co/test/test/resolve/${"a".repeat(40)}/fake.gguf` };
  const db = openDatabase(config.DB_PATH); cleanup.push(() => db.close());
  const pool = new EnginePool([new UciProcess(process.execPath, { args: [new URL("../fixtures/fake-uci.ts", import.meta.url).pathname, "evidence", commands] })]); cleanup.push(() => pool.kill()); await pool.start();
  const analyzer = new Analyzer(pool), jobs = new ReviewJobs(analyzer, reviewsRepository(db)); cleanup.push(() => jobs.close());
  const runtime = new LlamaServer(config, { manifest: async () => [entry], freeMemory: () => 100000, loadTimeoutMs: 2000 }); cleanup.push(() => runtime.close());
  const narrator = new Narrator(config, runtime, verificationContext);
  const server = Bun.serve({ hostname: "127.0.0.1", port: 0, routes: createRoutes(config, pool, db, createLogger("error"), analyzer, undefined, jobs, narrator), fetch: () => new Response("Not found", { status: 404 }) }); cleanup.push(() => server.stop(true));
  const post = (route: string, body: unknown, client?: string, signal?: AbortSignal) => fetch(new URL(route, server.url), { method: "POST", headers: { "Content-Type": "application/json", ...(client ? { "x-narration-client": client } : {}) }, body: JSON.stringify(body), ...(signal ? { signal } : {}) });
  const start = await post("/api/reviews", { pgn }); expect(start.status).toBe(202); const { reviewId } = await start.json();
  const review = await completedReview(await fetch(new URL(`/api/reviews/${reviewId}/events`, server.url)));
  return { post, server, reviewId, review, analyzer, narrator, runtime, log, requests, commands, pool };
}
async function completedReview(response: Response) {
  for await (const e of readSse(response)) if (e.event === "done") return reviewSchema.parse(JSON.parse(e.data));
  throw new Error("No review completion");
}
async function collect(response: Response) {
  expect(response.status).toBe(200); expect(response.headers.get("Content-Type")).toBe("text/event-stream"); expect(response.headers.get("X-Request-Id")).toBeTruthy();
  const events: NarrationEvent[] = [];
  for await (const event of readSse(response)) { expect(event.event).not.toBe("error"); events.push({ event: event.event, data: JSON.parse(event.data) } as NarrationEvent); }
  const done = events.find((e): e is Extract<NarrationEvent, { event: "done" }> => e.event === "done"); expect(done).toBeDefined();
  return { events, done: done!.data };
}
async function until(check: () => boolean, message: string) {
  const deadline = Date.now() + 3000; while (!check()) { if (Date.now() > deadline) throw new Error(message); await Bun.sleep(5); }
}

test("stored review explanation uses fake llama, verified typed claims and no engine search or imported text", async () => {
  const app = await launch(), calls = spyOn(app.analyzer, "analyze"); cleanup.push(() => calls.mockRestore());
  const narrate = spyOn(app.narrator, "explain"); cleanup.push(() => narrate.mockRestore());
  await app.pool.kill(); const commands = readFileSync(app.commands, "utf8");
  const result = await collect(await app.post(`/api/reviews/${app.reviewId}/explain`, { ply: 1, level: "intermediate" }));
  expect(result.done.mode).toBe("model"); expect(result.done.metrics.healthy).toBe(true); expect(calls).not.toHaveBeenCalled(); expect(readFileSync(app.commands, "utf8")).toBe(commands);
  const [packet, request] = narrate.mock.calls[0]!;
  expect(packet.eval).toEqual(app.review.plies[0]!.analysis.score); expect(packet.playedMove).toMatchObject({ move: app.review.plies[0]!.move, winBefore: app.review.plies[0]!.winBefore, winAfter: app.review.plies[0]!.winAfter, classification: app.review.plies[0]!.classification });
  expect(request).toMatchObject({ fen: app.review.plies[0]!.fenBefore, move: "e2e4", type: "why_mistake" });
  const claims = result.events.find((e): e is Extract<NarrationEvent, { event: "claims" }> => e.event === "claims")!.data.claims;
  expect(claims.some(c => c.type === "played_move" && c.status === "verified")).toBe(true);
  for (const claim of claims.filter(c => c.status === "verified")) expect(verificationContext(packet).verify(claim as Claim)).not.toBeNull();
  expect(result.events.find(e => e.event === "postcheck")!.data).toMatchObject({ ok: true });
  const prompts = readFileSync(app.requests, "utf8");
  for (const hostile of ["INJECT_IGNORE_CLAIMS", "UNTRUSTED_PLAYER", "SEND_THIS_TO_MODEL"]) expect(prompts).not.toContain(hostile);
  expect(prompts).toContain("narrator.concept-selection.v2"); expect(prompts).toContain(packet.position.fen);
  expect((await collect(await app.post(`/api/reviews/${app.reviewId}/explain`, { ply: 1, level: "intermediate" }))).done.cached).toBe(true);
});
test("missing model falls back to a verified template explanation using stored analysis", async () => {
  const app = await launch("model", "normal", true);
  const result = await collect(await app.post(`/api/reviews/${app.reviewId}/explain`, { ply: 2, level: "beginner" }));
  expect(result.done.mode).toBe("template"); expect(result.done.text).toContain("You played e5."); expect(result.done.text).toContain("answers with"); expect(result.done.text).toContain("Instead, try");
  expect(result.events.some(e => e.event === "status" && e.data.state === "template" && e.data.message?.includes("Missing model"))).toBe(true);
  expect(await Bun.file(app.log).exists()).toBe(false);
});
test("template mode never starts fake llama, and good moves select why_good", async () => {
  const app = await launch("template"), narrate = spyOn(app.narrator, "explain"); cleanup.push(() => narrate.mockRestore());
  // A stored legal line-1 move is good regardless of a noisy after score.
  const best = app.review.plies[0]!.analysis.lines[0]!.move;
  const started = await app.post("/api/reviews", { pgn: `1.${best.san} *` }), { reviewId } = await started.json();
  await completedReview(await fetch(new URL(`/api/reviews/${reviewId}/events`, app.server.url)));
  const result = await collect(await app.post(`/api/reviews/${reviewId}/explain`, { ply: 1, level: "advanced" }));
  expect(result.done.mode).toBe("template"); expect(narrate.mock.calls[0]![1].type).toBe("why_good"); expect(await Bun.file(app.log).exists()).toBe(false);
});
test("unsupported fake-model drafts are never emitted as review prose", async () => {
  const app = await launch("model", "unsupported");
  const result = await collect(await app.post(`/api/reviews/${app.reviewId}/explain`, { ply: 1, level: "beginner" }));
  expect(result.done.mode).toBe("template"); expect(result.done.metrics.attempts).toBe(1);
  for (const e of result.events.filter(e => e.event === "token")) { expect(e.data.text).not.toContain("h6"); expect(e.data.text).not.toContain("Qh5#"); }
  expect(result.events.find(e => e.event === "postcheck")!.data).toMatchObject({ ok: true });
});
test("review explanation validates ply, level, unknown fields, client id and missing stored analyses", async () => {
  const app = await launch("template"), route = `/api/reviews/${app.reviewId}/explain`;
  for (const body of [{ ply: 0, level: "beginner" }, { ply: 1.5, level: "beginner" }, { ply: 1, level: "expert" }, { ply: 1, level: "beginner", fen: "override" }]) expect((await app.post(route, body)).status).toBe(400);
  const narration = spyOn(app.narrator, "explain"); cleanup.push(() => narration.mockRestore());
  await collect(await app.post(route, { ply: 1 }));
  expect(narration.mock.calls[0]![1].level).toBe("intermediate");
  expect((await app.post(route, { ply: 99, level: "beginner" })).status).toBe(404);
  expect((await app.post("/api/reviews/missing/explain", { ply: 1, level: "beginner" })).status).toBe(404);
  expect((await app.post(route, { ply: 1, level: "beginner" }, "bad client")).status).toBe(400);
  expect((await fetch(new URL(route, app.server.url))).status).toBe(405);
});
test("position and review explanations share per-client supersession; disconnect stops stalled fake llama", async () => {
  const app = await launch("model", "generation-stall");
  await app.runtime.ensureReady(new AbortController().signal);
  const first = app.post(`/api/reviews/${app.reviewId}/explain`, { ply: 1, level: "beginner" }, "same-client");
  await until(() => Bun.file(app.requests).size > 0, "Fake llama never received review request");
  const controller = new AbortController();
  const second = await app.post("/api/explain", { fen: "7k/6Q1/5K2/8/8/8/8/8 b - - 0 1", type: "why_best", level: "beginner" }, "same-client", controller.signal);
  const ended = []; for await (const e of readSse(await first)) ended.push(e);
  expect(ended.some(e => e.event === "error" && JSON.parse(e.data).error.code === "aborted")).toBe(true); expect(ended.some(e => e.event === "done")).toBe(false);
  const reader = second.body!.getReader(); await reader.read(); controller.abort(); await reader.cancel().catch(() => {});
  await Bun.sleep(30); expect(readFileSync(app.requests, "utf8").trim().split("\n").length).toBeLessThanOrEqual(2);
});
