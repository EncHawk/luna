import { afterEach, expect, spyOn, test } from "bun:test";
import { chmodSync, mkdtempSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { startServer } from "../../server";
import { loadConfig } from "../../server/config";
import { openDatabase } from "../../server/db";
import { SettingsService } from "../../server/settings";
import { Narrator } from "../../server/narrator/explain";
import { LlamaServer } from "../../server/narrator/llama-server";
import { settingsSchema, settingsUpdateSchema } from "../../shared/schemas";
import { START_FEN } from "../../shared/constants";
import { readSse } from "../../web/api/stream";
const cleanup: (() => unknown | Promise<unknown>)[] = [];
afterEach(async () => { for (const close of cleanup.splice(0).reverse()) await close(); });
async function launch() {
  const dir = mkdtempSync(join(tmpdir(), "luna-settings-")), engine = join(dir, "engine"), path = join(dir, "app.db"); cleanup.push(() => rmSync(dir, { recursive: true, force: true }));
  writeFileSync(engine, `#!/bin/sh\nexec '${process.execPath}' '${new URL("../fixtures/fake-uci.ts", import.meta.url).pathname}' evidence\n`); chmodSync(engine, 0o755);
  const config = { ...loadConfig({ NARRATOR_PROVIDER: "llama", STOCKFISH_PATH: engine, ENGINE_POOL_SIZE: "1", NARRATOR_MODE: "template", NARRATOR_MODEL_PATH: join(dir, "missing.gguf"), DB_PATH: path, LOG_LEVEL: "error" }), PORT: 0 };
  const app = await startServer(config); cleanup.push(() => app.close());
  const request = (route: string, body?: unknown, method = "PUT") => fetch(new URL(route, app.server.url), { ...(body === undefined ? {} : { method, headers: { "Content-Type": "application/json" }, body: JSON.stringify(body) }) });
  return { ...app, config, dir, path, request };
}
test("settings partial PUT preserves other values, persists across restart and validates all boundaries", async () => {
  const app = await launch(), initial = settingsSchema.parse(await (await app.request("/api/settings")).json());
  expect(initial).toMatchObject({ depth: 18, multipv: 3, narratorMode: "template", defaultLevel: "intermediate", theme: "system", humanRating: 1500 });
  expect(settingsUpdateSchema.parse({ theme: "light" })).toEqual({ theme: "light" });
  const changed = await app.request("/api/settings", { depth: 12, theme: "light", defaultLevel: "advanced", showThreats: true, orientation: "b" }); expect(changed.status).toBe(200); expect(changed.headers.get("x-request-id")).toBeTruthy();
  const saved = await (await app.request("/api/settings", { humanRating: 1900 })).json(); expect(saved).toMatchObject({ depth: 12, theme: "light", defaultLevel: "advanced", humanRating: 1900 });
  for (const patch of [{ depth: 7 }, { depth: 31 }, { multipv: 0 }, { multipv: 6 }, { reviewDepth: 9 }, { reviewDepth: 25 }, { humanRating: 1200 }, { theme: "neon" }, { showThreats: 1 }, { defaultLevel: "expert" }, { orientation: "white" }, { narratorMode: "cloud" }, { narratorModelFile: "../model.gguf" }, { secret: true }]) expect((await app.request("/api/settings", patch)).status).toBe(400);
  expect(await (await app.request("/api/settings")).json()).toEqual(saved);
  await app.close(); const db = openDatabase(app.path); try { expect(new SettingsService(db, app.config).get()).toEqual(saved); expect(new SettingsService(db, { ...app.config, NARRATOR_MODE: "hybrid" }).get()).toMatchObject({ depth: 12, narratorMode: "hybrid" }); } finally { db.close(); }
});
test("saved defaults affect analysis and review depth, while narrator changes affect health and fallback", async () => {
  const app = await launch();
  expect((await app.request("/api/settings", { depth: 10, multipv: 1, reviewDepth: 12, narratorMode: "model" })).status).toBe(200);
  expect(await (await app.request("/api/health")).json()).toMatchObject({ narrator: { mode: "model", state: "idle" } });
  const analysis = await (await app.request("/api/analyze", { fen: START_FEN }, "POST")).json(); expect(analysis).toMatchObject({ depth: 10, multipv: 1 });
  const { reviewId } = await (await app.request("/api/reviews", { pgn: "1.e4 *" }, "POST")).json();
  for await (const e of readSse(await app.request(`/api/reviews/${reviewId}/events`))) if (e.event === "done") expect(JSON.parse(e.data)).toMatchObject({ depth: 12, multipv: 3, status: "done" });
  const narration = spyOn(Narrator.prototype, "explain"); cleanup.push(() => narration.mockRestore());
  for await (const _event of readSse(await app.request("/api/explain", { fen: START_FEN, type: "why_best", level: "beginner" }, "POST"))) {}
  expect(narration.mock.calls[0]![0].meta).toMatchObject({ depth: 10, multipv: 1 });
  const events = []; for await (const e of readSse(await app.request(`/api/reviews/${reviewId}/explain`, { ply: 1, level: "beginner" }, "POST"))) events.push(e);
  expect(JSON.parse(events.find(e => e.event === "done")!.data)).toMatchObject({ mode: "template" });
  expect((await app.request("/api/settings", { narratorMode: "template" })).status).toBe(200);
  expect(await (await app.request("/api/health")).json()).toMatchObject({ narrator: { mode: "template", state: "template" } });
});
test("model choices expose installed manifest files only; selecting a missing or unknown file changes nothing", async () => {
  const app = await launch(), choices = await (await app.request("/api/settings/models")).json(); expect(choices.length).toBeGreaterThan(0); expect(choices.every((m: { installed: boolean }) => !m.installed)).toBe(true);
  const before = await (await app.request("/api/settings")).json();
  for (const name of ["unknown.gguf", choices[0].file]) expect((await app.request("/api/settings", { narratorModelFile: name })).status).toBe(400);
  expect(await (await app.request("/api/settings")).json()).toEqual(before);
  // Dummy bytes exercise selection, not inference; runtime hash checks still guard actual loading.
  writeFileSync(join(app.dir, choices[0].file), "test-placeholder");
  const configure = spyOn(LlamaServer.prototype, "reconfigure"); cleanup.push(() => configure.mockRestore());
  expect((await app.request("/api/settings", { narratorModelFile: choices[0].file })).status).toBe(200); expect(configure).toHaveBeenCalledTimes(1); expect(configure.mock.calls[0]![0]).toBe(join(app.dir, choices[0].file));
  expect((await app.request("/api/settings", { narratorModelFile: null })).status).toBe(200);
});
test("concurrent partial saves merge, and apply failures do not persist or poison the queue", async () => {
  const app = await launch(); await Promise.all([app.request("/api/settings", { theme: "dark" }), app.request("/api/settings", { orientation: "w" })]); expect(await (await app.request("/api/settings")).json()).toMatchObject({ theme: "dark", orientation: "w" });
  const db = openDatabase(":memory:"); try {
    const settings = new SettingsService(db, app.config), original = settings.get(); settings.apply = async () => { throw new Error("reconfigure failed"); };
    await expect(settings.update({ depth: 20 })).rejects.toThrow("reconfigure failed"); expect(settings.get()).toEqual(original); expect(new SettingsService(db, app.config).get()).not.toMatchObject({ depth: 20 });
    settings.apply = async () => {}; expect(await settings.update({ depth: 22 })).toMatchObject({ depth: 22 });
  } finally { db.close(); }
});
test("a narrator setting change cancels an active explanation without claiming completion", async () => {
  const app = await launch(); let entered = false;
  const mock = spyOn(Narrator.prototype, "explain").mockImplementation(async function* (_packet, _request, signal) {
    entered = true; yield { event: "status", data: { state: "checking" } };
    await new Promise<void>((_resolve, reject) => { signal.addEventListener("abort", () => reject(signal.reason), { once: true }); });
  }); cleanup.push(() => mock.mockRestore());
  const response = await app.request("/api/explain", { fen: START_FEN, type: "why_best", level: "beginner" }, "POST"), reader = readSse(response)[Symbol.asyncIterator](); await reader.next(); expect(entered).toBe(true);
  expect((await app.request("/api/settings", { narratorMode: "model" })).status).toBe(200);
  const rest = []; while (true) { const next = await reader.next(); if (next.done) break; rest.push(next.value); }
  expect(rest.some(e => e.event === "done")).toBe(false); expect(rest.some(e => e.event === "error" && JSON.parse(e.data).error.code === "aborted")).toBe(true);
});

test("saved explanation level reaches changed positions, review, hints and reveal and survives restart", async () => {
  const app = await launch();
  await app.request("/api/settings", { defaultLevel: "advanced", depth: 8, multipv: 1 });
  const narration = spyOn(Narrator.prototype, "explain"); cleanup.push(() => narration.mockRestore());
  const explain = async (route: string, body: unknown) => {
    const response = await app.request(route, body, "POST"); expect(response.status).toBe(200);
    const events = []; for await (const e of readSse(response)) events.push(e);
    expect(events.at(-1)?.event).toBe("done");
    expect(narration.mock.calls.at(-1)![1].level).toBe("advanced");
  };
  for (const fen of [START_FEN, "rnbqkbnr/pppppppp/8/8/4P3/8/PPPP1PPP/RNBQKBNR b KQkq - 0 1"]) await explain("/api/explain", { fen, type: "why_best" });
  const { reviewId } = await (await app.request("/api/reviews", { pgn: "1.e4 *", depth: 10 }, "POST")).json();
  for await (const _event of readSse(await app.request(`/api/reviews/${reviewId}/events`))) {}
  await explain(`/api/reviews/${reviewId}/explain`, { ply: 1 });
  const round = await (await app.request("/api/socratic/start", { source: "board", fen: START_FEN }, "POST")).json();
  const hint = await (await app.request("/api/socratic/hint", { handleId: round.handleId }, "POST")).json();
  expect(hint).toMatchObject({ level: 1, scoreCap: 90 });
  expect(hint.text).toBe("Assess piece activity and prophylaxis.");
  const result = await (await app.request("/api/socratic/guess", { handleId: round.handleId, move: "a2a3" }, "POST")).json();
  expect(result.explainRequest.level).toBe("advanced");
  await explain("/api/socratic/explain", { handleId: round.handleId });
  await app.close();
  const restarted = await startServer(app.config); cleanup.push(() => restarted.close());
  expect(await (await fetch(new URL("/api/settings", restarted.server.url))).json()).toMatchObject({ defaultLevel: "advanced" });
});

test("idle model progress SSE survives the server's idle limit and delivers a heartbeat", async () => {
  const app = await launch(), controller = new AbortController();
  const response = await fetch(new URL("/api/models/download/events", app.server.url), { signal: AbortSignal.any([controller.signal, AbortSignal.timeout(20000)]), headers: { "X-Model-Manager": "1" } });
  expect(response.status).toBe(200);
  const reader = response.body!.getReader(); let text = "";
  try {
    while (!text.includes(": heartbeat")) { const { done, value } = await reader.read(); if (done) throw new Error("Idle SSE closed before its heartbeat"); text += new TextDecoder().decode(value); }
    expect(text).toContain("event: progress"); expect(text).toContain(": heartbeat");
  } finally { controller.abort(); try { await reader.cancel(); } catch {} try { reader.releaseLock(); } catch {} }
}, 22000);
