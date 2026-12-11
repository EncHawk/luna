import { afterEach, expect, test } from "bun:test";
import { chmodSync, mkdtempSync, rmSync, writeFileSync } from "node:fs";
import { join } from "node:path";
import { tmpdir } from "node:os";
import { LlamaServer } from "../../server/narrator/llama-server";
import { LocalChatClient, type ModelRuntime } from "../../server/narrator/client";
import { Narrator } from "../../server/narrator/explain";
import { verificationContext } from "../../server/facts/narration";
import { loadConfig } from "../../server/config";
import { startServer } from "../../server";
import { EnginePool } from "../../server/engine/pool";
import { UciProcess } from "../../server/engine/uci-process";
import { Analyzer } from "../../server/engine/analyze";
import { explain } from "../../server/http/handlers/explain";
import { withRequestLog } from "../../server/http/middleware";
import { createLogger } from "../../server/log";
import { readSse } from "../../web/api/stream";
import { renderTemplateNarration as templateProse } from "../../server/narrator/levels";
import { selectClaims } from "../../server/narrator/claims";
import { verifyClaims } from "../../server/narrator/verify";
import { evidencePacketSchema } from "../../shared/schemas";
import type { Claim, EvidencePacket, ExplainRequest, NarrationEvent } from "../../shared/types";
import type { ModelEntry } from "../../server/narrator/models";
const renderTemplateNarration = (packet: EvidencePacket, level: ExplainRequest["level"], claims: Claim[], request?: ExplainRequest) => templateProse(packet, level, claims, request, verificationContext(packet));
const packet = evidencePacketSchema.parse(await Bun.file(new URL("../fixtures/evidence/01-start.json", import.meta.url)).json());
const req: ExplainRequest = { fen: packet.position.fen, type: "why_best", level: "beginner" };
const signal = () => new AbortController().signal;
const cleanups: (() => unknown | Promise<unknown>)[] = [];
afterEach(async () => { for (const close of cleanups.splice(0).reverse()) await close(); });
function directory() { const dir = mkdtempSync(join(tmpdir(), "luna-narrator-")); cleanups.push(() => rmSync(dir, { recursive: true, force: true })); return dir; }
const safe = renderTemplateNarration(packet, req.level, verifyClaims(selectClaims(packet, req), verificationContext(packet)), req);
async function collect(narrator: Narrator, input = req, abort = signal()) {
  const events: NarrationEvent[] = []; for await (const e of narrator.explain(packet, input, abort)) events.push(e);
  const done = events.find((e): e is Extract<NarrationEvent, { event: "done" }> => e.event === "done")!;
  return { events, ...done.data };
}
function stub(sequence: (string | "error" | "stall")[]) {
  let calls = 0, cancelled = 0;
  const prompts: unknown[] = [], temperatures: number[] = [];
  const server = Bun.serve({ hostname: "127.0.0.1", port: 0, async fetch(r) {
    if (new URL(r.url).pathname === "/health") return Response.json({ status: "ok" });
    const body = await r.json(); prompts.push(body.messages); temperatures.push(body.temperature);
    const output = sequence[Math.min(calls++, sequence.length - 1)]!;
    if (output === "error") return new Response("error", { status: 500 });
    const enc = new TextEncoder();
    const stream = new ReadableStream<Uint8Array>({
      start(c) {
        if (output === "stall") return;
        // Split bytes within SSE records and UTF-8 to exercise streaming parsing.
        const text = `: keepalive\r\ndata: ${JSON.stringify({ choices: [{ delta: { content: output } }] })}\r\n\r\ndata: ${JSON.stringify({ choices: [], usage: { completion_tokens: 35 } })}\n\ndata: [DONE]\n\n`;
        const bytes = enc.encode(text); for (let i = 0; i < bytes.length; i += 7) c.enqueue(bytes.slice(i, i + 7)); c.close();
      }, cancel() { cancelled++; },
    });
    return new Response(stream, { headers: { "Content-Type": "text/event-stream" } });
  } });
  cleanups.push(() => server.stop(true));
  const client = new LocalChatClient(String(server.url));
  const runtime: ModelRuntime = { state: "ready", modelHash: "fake-hash", loadMs: 0, peakMemoryBytes: 123456,
    async ensureReady() {}, generate: (...args) => client.generate(...args), async stop() {} };
  return { runtime, prompts, temperatures, get calls() { return calls; }, get cancelled() { return cancelled; } };
}
const narratorFor = (runtime: ModelRuntime, mode: "model" | "hybrid" = "model", timeout = 1000) => new Narrator({ NARRATOR_MODE: mode, NARRATOR_MAX_TOKENS: 220, NARRATOR_TEMPERATURE: .3 }, runtime, verificationContext, timeout);
test("OpenAI-compatible fragmented stream produces checked model prose and cache hit", async () => {
  const s = stub([safe]), narrator = narratorFor(s.runtime);
  const result = await collect(narrator);
  expect(result.mode).toBe("model"); expect(result.text).toBe(safe); expect(result.metrics.completionTokens).toBe(35);
  expect(result.events.filter(e => e.event === "token").map(e => e.data.text).join("")).toBe(safe);
  expect((await collect(narrator)).cached).toBe(true); expect(s.calls).toBe(1);
  expect(JSON.stringify(s.prompts)).toContain(packet.position.fen);
});
test("verified summaries are retried until the model talks through the line", async () => {
  const summary = verifyClaims(selectClaims(packet, req), verificationContext(packet)).slice(0, 3).map(c => c.text).join(" ");
  const s = stub([summary, safe]), result = await collect(narratorFor(s.runtime));
  expect(result.mode).toBe("model"); expect(result.text).toBe(safe); expect(s.calls).toBe(2);
  expect(result.events.filter(e => e.event === "token").map(e => e.data.text).join("")).toBe(safe);
});
test("postcheck regenerates at lower temperature and never emits a rejected draft", async () => {
  const s = stub(["Your knight on h6 wins with Qh5#.", safe]);
  const result = await collect(narratorFor(s.runtime));
  expect(result.mode).toBe("model"); expect(s.calls).toBe(2); expect(s.temperatures[1]).toBeLessThan(s.temperatures[0]!);
  expect(JSON.stringify(s.prompts[1])).toContain("unsupported");
  expect(result.events.filter(e => e.event === "token").map(e => e.data.text).join("")).not.toContain("h6");
});
test("three failed drafts fall to hybrid verified sentences and a factual-free wrapper", async () => {
  const wrapper = "Focus on the verified ideas. Takeaway: compare the options before choosing your move.";
  const s = stub(["Qh5# wins on h6.", "Qh5# wins on h6.", "Qh5# wins on h6.", wrapper]);
  const result = await collect(narratorFor(s.runtime));
  expect(result.events).toContainEqual({ event: "status", data: { state: "hybrid", message: expect.stringContaining("did not pass evidence or length checks") } });
  expect(result.mode).toBe("hybrid"); expect(result.text).toContain(wrapper); expect(result.text).toContain("engine's first choice"); expect(s.calls).toBe(4);
});
test("hybrid gives the model no packet and rejects invented factual wrappers", async () => {
  const s = stub(["Your queen wins.", "Focus on the verified ideas. Takeaway: compare the options."]);
  const result = await collect(narratorFor(s.runtime, "hybrid"));
  expect(result.mode).toBe("hybrid"); expect(result.text).not.toContain("queen wins"); expect(JSON.stringify(s.prompts)).not.toContain("c1:");
});
test("healthy model failures fall back to template without being cached", async () => {
  const s = stub(["error"]), narrator = narratorFor(s.runtime);
  expect((await collect(narrator)).mode).toBe("template"); const calls = s.calls;
  expect((await collect(narrator)).cached).toBe(false); expect(s.calls).toBeGreaterThan(calls);
});
test("stalled streams time out, retry once per mode and fall back", async () => {
  const s = stub(["stall"]), result = await collect(narratorFor(s.runtime, "model", 25));
  expect(result.mode).toBe("template"); expect(s.calls).toBe(4);
});
test("disconnect aborts generation without retries or a false done", async () => {
  const s = stub(["stall"]), controller = new AbortController();
  const pending = collect(narratorFor(s.runtime), req, controller.signal);
  while (!s.calls) await Bun.sleep(2);
  controller.abort(); await expect(pending).rejects.toBeDefined(); expect(s.calls).toBe(1);
});
test("client refuses remote origins and redirecting local completions", async () => {
  for (const url of ["https://127.0.0.1", "http://localhost", "http://example.com", "http://127.0.0.1@evil.com", "http://127.0.0.1/path"]) expect(() => new LocalChatClient(url)).toThrow();
  const server = Bun.serve({ hostname: "127.0.0.1", port: 0, fetch() { return Response.redirect("https://example.com"); } }); cleanups.push(() => server.stop(true));
  const client = new LocalChatClient(String(server.url));
  await expect((async () => { for await (const _ of client.generate([], { maxTokens: 20, temperature: .3 }, signal())) {} })()).rejects.toThrow();
});
async function managed(scenario = "normal", overrides: { freeMemory?: () => number; minLlamaCpp?: string; idleMinutes?: number; loadTimeoutMs?: number } = {}) {
  const dir = directory(), path = join(dir, "fake model.gguf"), binary = join(dir, "fake llama"), log = join(dir, "args.json");
  // Filename in a manifest is portable; the parent directory may contain spaces.
  const modelPath = join(dir, "fake.gguf"); await Bun.write(modelPath, "fake-weight-bytes");
  const fixture = new URL("../fixtures/fake-llama.ts", import.meta.url).pathname;
  writeFileSync(binary, `#!/bin/sh\nexec '${process.execPath}' '${fixture}' --scenario '${scenario}' --log '${log}' "$@"\n`); chmodSync(binary, 0o755);
  const entry: ModelEntry = { name: "fake", file: "fake.gguf", sha256: new Bun.CryptoHasher("sha256").update("fake-weight-bytes").digest("hex"), sizeBytes: 17, quantization: "test", license: "test-only", minLlamaCpp: overrides.minLlamaCpp ?? "b8110", promptVersion: "narrator.v1", url: `https://huggingface.co/test/test/resolve/${"a".repeat(40)}/fake.gguf` };
  const config = loadConfig({ NARRATOR_PROVIDER: "llama", LLAMA_SERVER_PATH: binary, NARRATOR_MODEL_PATH: modelPath, NARRATOR_MODE: "model" });
  const runtime = new LlamaServer({ ...config, NARRATOR_IDLE_MINUTES: overrides.idleMinutes ?? 30 }, { manifest: async () => [entry], freeMemory: overrides.freeMemory ?? (() => 100000), loadTimeoutMs: overrides.loadTimeoutMs ?? 2000 });
  cleanups.push(() => runtime.close()); return { runtime, entry, modelPath, log, path };
}
test("manager coalesces cold starts, pins process flags, checks health, generates and stops", async () => {
  const { runtime, log } = await managed();
  expect(runtime.state).toBe("idle"); await Promise.all([runtime.ensureReady(signal()), runtime.ensureReady(signal())]);
  expect(runtime.state).toBe("ready"); expect(runtime.loadMs).toBeGreaterThan(0); expect(runtime.modelHash).not.toBe("unavailable");
  const args = JSON.parse(await Bun.file(log).text()); expect(args).toContain("--offline"); expect(args[args.indexOf("--host") + 1]).toBe("127.0.0.1"); expect(args[args.indexOf("--parallel") + 1]).toBe("1");
  const result = await collect(narratorFor(runtime)); expect(result.mode).toBe("model");
  await runtime.stop(); expect(runtime.state).toBe("idle");
});
test("missing weights and RAM shortage never spawn a model server", async () => {
  const m = await managed(); rmSync(m.modelPath); await expect(m.runtime.ensureReady(signal())).rejects.toThrow("Missing model"); expect(m.runtime.state).toBe("template"); expect(await Bun.file(m.log).exists()).toBe(false);
  const low = await managed("normal", { freeMemory: () => 0 }); await expect(low.runtime.ensureReady(signal())).rejects.toThrow("RAM"); expect(await Bun.file(low.log).exists()).toBe(false);
});
test("bad hash and unsupported build fail before model startup", async () => {
  const m = await managed(); await Bun.write(m.modelPath, "FAKE-weight-bytes"); await expect(m.runtime.ensureReady(signal())).rejects.toThrow("SHA-256");
  const old = await managed("normal", { minLlamaCpp: "b9999" }); await expect(old.runtime.ensureReady(signal())).rejects.toThrow("b9999"); expect(await Bun.file(old.log).exists()).toBe(false);
});
test("loading deadline kills the child and gives template status", async () => {
  const { runtime } = await managed("load-stall", { loadTimeoutMs: 75 }); await expect(runtime.ensureReady(signal())).rejects.toBeDefined(); expect(runtime.state).toBe("template");
});
test("idle shutdown restarts lazily", async () => {
  const { runtime } = await managed("normal", { idleMinutes: .001 }); await runtime.ensureReady(signal()); await Bun.sleep(150); expect(runtime.state).toBe("idle"); await runtime.ensureReady(signal()); expect(runtime.state).toBe("ready");
});
test("first model crash can respawn; second disables the session", async () => {
  const { runtime } = await managed("crash"); await runtime.ensureReady(signal());
  for (let i = 0; i < 2; i++) {
    await expect((async () => { for await (const _ of runtime.generate([], { maxTokens: 20, temperature: .3 }, signal())) {} })()).rejects.toThrow();
    await Bun.sleep(30);
    if (!i) { expect(runtime.state).toBe("idle"); await runtime.ensureReady(signal()); }
  }
  expect(runtime.state).toBe("template"); await expect(runtime.ensureReady(signal())).rejects.toThrow();
});
async function http(mode = "template") {
  const dir = directory(), enginePath = join(dir, "engine");
  writeFileSync(enginePath, `#!/bin/sh\nexec '${process.execPath}' '${new URL("../fixtures/fake-uci.ts", import.meta.url).pathname}' evidence\n`); chmodSync(enginePath, 0o755);
  const app = await startServer({ ...loadConfig({ NARRATOR_PROVIDER: "llama", STOCKFISH_PATH: enginePath, NARRATOR_MODE: mode, NARRATOR_MODEL_PATH: join(dir, "missing.gguf"), DB_PATH: join(dir, "app.db"), ENGINE_POOL_SIZE: "1", LOG_LEVEL: "error" }), PORT: 0 });
  cleanups.push(() => app.close()); return app;
}
test("full app HTTP explains without model weights at all three levels", async () => {
  const { server } = await http();
  for (const level of ["beginner", "intermediate", "advanced"]) {
    const response = await fetch(new URL("/api/explain", server.url), { method: "POST", body: JSON.stringify({ ...req, level }) });
    expect(response.headers.get("Content-Type")).toBe("text/event-stream"); expect(response.headers.get("x-request-id")).toBeTruthy();
    const events = []; for await (const e of readSse(response)) events.push({ event: e.event, data: JSON.parse(e.data) });
    expect(events.map(e => e.event).slice(0, 2)).toEqual(["evidence", "claims"]); expect(events.at(-1)).toMatchObject({ event: "done", data: { mode: "template" } });
    expect(events.filter(e => e.event === "token").map(e => e.data.text).join("")).toBe(events.at(-1)!.data.text);
  }
});
test("model mode with missing weights falls back and health reports the reason", async () => {
  const { server } = await http("model"); const response = await fetch(new URL("/api/explain", server.url), { method: "POST", body: JSON.stringify(req) });
  const events = []; for await (const e of readSse(response)) events.push({ event: e.event, data: JSON.parse(e.data) });
  expect(events[0]).toMatchObject({ event: "status", data: { state: "loading_model" } }); expect(events.at(-1)).toMatchObject({ event: "done", data: { mode: "template" } });
  expect((await (await fetch(new URL("/api/health", server.url))).json()).narrator).toMatchObject({ state: "template", error: expect.stringContaining("Missing model") });
});
test("HTTP validation rejects illegal moves, missing comparison input and prompt overrides", async () => {
  const { server } = await http();
  for (const [input, status] of [[{ ...req, move: "e2e5" }, 422], [{ ...req, type: "compare" }, 400], [{ ...req, question: "x".repeat(301) }, 400], [{ ...req, packet }, 400], [{ ...req, type: "why_mistake" }, 400]]) {
    const response = await fetch(new URL("/api/explain", server.url), { method: "POST", body: JSON.stringify(input) }); expect(response.status).toBe(status as number);
  }
});
test("hybrid HTTP SSE uses real pipeline with fake engine and fake local model", async () => {
  const dir = directory(), pool = new EnginePool([new UciProcess(process.execPath, { args: [new URL("../fixtures/fake-uci.ts", import.meta.url).pathname, "evidence"] })]);
  await pool.start(); cleanups.push(() => pool.kill()); const analyzer = new Analyzer(pool);
  const s = stub(["Focus on the verified ideas. Takeaway: compare the options before choosing your move."]);
  const narrator = narratorFor(s.runtime, "hybrid");
  const server = Bun.serve({ hostname: "127.0.0.1", port: 0, fetch: withRequestLog(r => explain(r, analyzer, narrator), createLogger("error")) }); cleanups.push(() => server.stop(true));
  const response = await fetch(server.url, { method: "POST", body: JSON.stringify(req) });
  const events = []; for await (const e of readSse(response)) events.push({ event: e.event, data: JSON.parse(e.data) });
  expect(events.at(-1)).toMatchObject({ event: "done", data: { mode: "hybrid" } }); expect(events.find(e => e.event === "claims")!.data.claims.every((c: { status: string }) => c.status === "verified")).toBe(true);
});

test("warm request metrics do not subtract a historical cold load", async () => {
  const s = stub([safe]); s.runtime.loadMs = 10000;
  const result = await collect(narratorFor(s.runtime));
  expect(result.metrics.loadMs).toBe(0); expect(result.metrics.firstTokenMs).toBeGreaterThan(0);
});
test("cancelled last cold-start waiter stops startup without disabling runtime", async () => {
  const { runtime, log } = await managed("load-stall", { loadTimeoutMs: 10000 });
  const controller = new AbortController(), pending = runtime.ensureReady(controller.signal).catch(error => error);
  try {
    const deadline = Date.now() + 5000;
    while (!await Bun.file(log).exists() && Date.now() < deadline) await Bun.sleep(5);
    expect(await Bun.file(log).exists()).toBe(true);
    controller.abort(); expect(await pending).toBeDefined();
    const stopped = Date.now() + 2000;
    while (runtime.state !== "idle" && Date.now() < stopped) await Bun.sleep(5);
    expect(runtime.state).toBe("idle"); expect(runtime.error).toBeUndefined();
  } finally { controller.abort(); await pending; }
});
test("one cancelled waiter leaves another caller's shared startup running", async () => {
  const { runtime } = await managed(); const c = new AbortController();
  const first = runtime.ensureReady(c.signal), second = runtime.ensureReady(signal()); c.abort();
  await expect(first).rejects.toBeDefined(); await second; expect(runtime.state).toBe("ready");
});
test("HTTP supersedes only the same client's explanation stream", async () => {
  const pool = new EnginePool([new UciProcess(process.execPath, { args: [new URL("../fixtures/fake-uci.ts", import.meta.url).pathname, "evidence"] })]);
  await pool.start(); cleanups.push(() => pool.kill());
  const s = stub(["stall", safe]), narrator = narratorFor(s.runtime), analyzer = new Analyzer(pool);
  const server = Bun.serve({ hostname: "127.0.0.1", port: 0, fetch: withRequestLog(r => explain(r, analyzer, narrator), createLogger("error")) }); cleanups.push(() => server.stop(true));
  const post = () => fetch(server.url, { method: "POST", headers: { "x-narration-client": "test-client" }, body: JSON.stringify(req) });
  const first = await post();
  const oldEvents = (async () => { const result = []; for await (const e of readSse(first)) result.push({ event: e.event, data: JSON.parse(e.data) }); return result; })();
  for (let i = 0; i < 200 && !s.calls; i++) await Bun.sleep(2);
  expect(s.calls).toBe(1);
  const next = await post(), newEvents = []; for await (const e of readSse(next)) newEvents.push({ event: e.event, data: JSON.parse(e.data) });
  expect(newEvents.at(-1)).toMatchObject({ event: "done", data: { mode: "model" } });
  expect((await oldEvents).at(-1)).toMatchObject({ event: "error", data: { error: { code: "aborted" } } });
});

test("cold-load crashes get one respawn before template fallback", async () => {
  const { runtime } = await managed("load-crash");
  await expect(runtime.ensureReady(signal())).rejects.toThrow("exited during load");
  expect(runtime.state).toBe("template"); await expect(runtime.ensureReady(signal())).rejects.toThrow();
});
test("forged selected fact is dropped before the local model sees the brief", async () => {
  const altered = structuredClone(packet), material = altered.facts.w.find(f => f.type === "material")!;
  if (material.type !== "material") throw new Error("Fixture needs material fact");
  material.data.balance = 999; material.text = "INJECTED FALSE CLAIM";
  const s = stub([renderTemplateNarration(altered, req.level, verifyClaims(selectClaims(altered, req), verificationContext(altered)), req)]), narrator = narratorFor(s.runtime);
  const events = []; for await (const event of narrator.explain(altered, req, signal())) events.push(event);
  const claims = events.find(e => e.event === "claims")!;
  expect(claims.event === "claims" && claims.data.claims.some(c => c.status === "dropped")).toBe(true);
  expect(JSON.stringify(s.prompts)).not.toContain("999"); expect(JSON.stringify(s.prompts)).not.toContain("INJECTED FALSE CLAIM");
  expect(events.at(-1)).toMatchObject({ event: "done", data: { mode: "model" } });
});

test("ambient proxy configuration cannot receive model requests", async () => {
  const m = await managed(), s = stub([safe]);
  const names = ["HTTP_PROXY", "HTTPS_PROXY", "ALL_PROXY", "http_proxy", "https_proxy", "all_proxy"];
  const original = Object.fromEntries(names.map(name => [name, process.env[name]]));
  try {
    for (const name of names) {
      process.env[name] = "http://127.0.0.1:9";
      expect((await collect(narratorFor(s.runtime))).mode).toBe("template");
      expect(s.calls).toBe(0); delete process.env[name];
    }
    process.env.HTTP_PROXY = "http://127.0.0.1:9";
    await expect(m.runtime.ensureReady(signal())).rejects.toThrow("proxy variables");
    expect(await Bun.file(m.log).exists()).toBe(false);
  } finally {
    for (const name of names) { if (original[name] === undefined) delete process.env[name]; else process.env[name] = original[name]; }
  }
});
