import { afterEach, expect, test } from "bun:test";
import { chmod, mkdtemp, readFile, rm, writeFile } from "node:fs/promises";
import { join } from "node:path";
import { tmpdir } from "node:os";
import { tinyGguf } from "../fixtures/gguf";
import { listHubRepo } from "../../server/narrator/huggingface";
import { ModelLibrary, DISK_MARGIN } from "../../server/narrator/library";
import { downloadModel, hubFetch } from "../../server/narrator/download";
import { LlamaServer } from "../../server/narrator/llama-server";
import { Narrator } from "../../server/narrator/explain";
import { verificationContext } from "../../server/facts/narration";
import { loadConfig } from "../../server/config";
import { openDatabase } from "../../server/db";
import { SettingsService } from "../../server/settings";
import { modelRoutes } from "../../server/http/model-routes";
import { withRequestLog } from "../../server/http/middleware";
import { createLogger } from "../../server/log";
import { evidencePacketSchema } from "../../shared/schemas";
import { readSse } from "../../web/api/stream";
const cleanup: (() => unknown | Promise<unknown>)[] = [];
afterEach(async () => { for (const close of cleanup.splice(0).reverse()) await close(); });
const revision = "a".repeat(40), data = tinyGguf("llama", "HF tiny", 32000), hash = new Bun.CryptoHasher("sha256").update(data).digest("hex");
async function fixture(options: { hash?: string | null; disk?: number; redirect?: string; slow?: boolean } = {}) {
  const directory = await mkdtemp(join(tmpdir(), "luna-hf-fake-")); cleanup.push(() => rm(directory, { recursive: true, force: true }));
  const calls: { path: string; range: string | null }[] = [];
  const server = Bun.serve({ hostname: "127.0.0.1", port: 0, fetch(req) {
    const url = new URL(req.url); calls.push({ path: url.pathname, range: req.headers.get("range") });
    if (url.pathname.startsWith("/api/models/")) return Response.json({ sha: revision, cardData: { license: "apache-2.0" }, siblings: [{ rfilename: "nested/model.gguf", size: data.length, lfs: options.hash === null ? null : { sha256: options.hash ?? hash, size: data.length } }, { rfilename: "README.md", size: 5 }, { rfilename: "../escape.gguf", size: 10 }] });
    if (url.pathname.includes("/resolve/")) return new Response(null, { status: 302, headers: { location: options.redirect ?? "https://cdn-lfs-us-1.hf.co/blob" } });
    const offset = Number(/^bytes=(\d+)-$/.exec(req.headers.get("range") ?? "")?.[1] ?? 0);
    const headers = offset ? { "Content-Range": `bytes ${offset}-${data.length - 1}/${data.length}` } : {};
    if (!options.slow) return new Response(data.subarray(offset), { status: offset ? 206 : 200, headers });
    let cursor = offset;
    return new Response(new ReadableStream({ async pull(out) { await Bun.sleep(8); if (cursor >= data.length) { out.close(); return; } out.enqueue(data.subarray(cursor, cursor + 1024)); cursor += 1024; } }), { status: offset ? 206 : 200, headers });
  } }); cleanup.push(() => server.stop(true));
  const get = (async (input: string | URL | Request, init?: RequestInit) => {
    const url = new URL(String(input)); return fetch(new URL(url.pathname + url.search, server.url), init);
  }) as unknown as typeof fetch;
  const library = new ModelLibrary(directory, { fetch: get, freeDisk: async () => options.disk ?? 10 * DISK_MARGIN }); cleanup.push(() => library.close());
  const install = () => library.install({ source: "hf", repo: "owner/model", revision, path: "nested/model.gguf", acceptLicense: true });
  return { directory, library, get, calls, install };
}
async function until(library: ModelLibrary, states = ["complete", "failed", "paused"]) {
  const deadline = Date.now() + 3000;
  while (!states.includes(library.status.state)) { if (Date.now() > deadline) throw new Error(`Timed out: ${JSON.stringify(library.status)}`); await Bun.sleep(5); }
  return library.status;
}
test("HF lists pinned sized GGUFs and licence; LFS redirect download verifies and publishes metadata", async () => {
  const f = await fixture(), listing = await listHubRepo("https://huggingface.co/owner/model", undefined, f.get);
  expect(listing).toMatchObject({ repo: "owner/model", revision, license: "apache-2.0", files: [{ file: "model.gguf", path: "nested/model.gguf", sizeBytes: data.length, sha256: hash }] });
  const progress: number[] = [], unsubscribe = f.library.subscribe(s => progress.push(s.bytes)); await f.install(); expect(await until(f.library)).toMatchObject({ state: "complete", error: null }); unsubscribe();
  expect((await f.library.installed(null))[0]).toMatchObject({ hashStatus: "verified", sha256: hash, architecture: "llama", contextLength: 32768, license: "apache-2.0" }); expect(progress).toContain(data.length); expect(f.calls.some(c => c.path === "/blob")).toBe(true);
});
test("no LFS hash records computed hash as unverified source", async () => {
  const f = await fixture({ hash: null }); await f.install(); expect(await until(f.library)).toMatchObject({ state: "complete", error: null }); expect((await f.library.installed(null))[0]).toMatchObject({ hashStatus: "unverified source", sha256: hash });
});
test("disk-full refusal performs no file download and leaves no job/partial", async () => {
  const f = await fixture({ disk: data.length + DISK_MARGIN - 1 }); await expect(f.install()).rejects.toThrow("1 GiB"); expect(f.calls.every(c => c.path.startsWith("/api/models/"))).toBe(true); expect(f.library.status.state).toBe("idle"); expect(await f.library.installed(null)).toEqual([]);
});
test("hash mismatch removes corrupt partial and never publishes model", async () => {
  const f = await fixture({ hash: "0".repeat(64) }); await f.install(); expect((await until(f.library)).error).toContain("SHA-256"); expect(await f.library.installed(null)).toEqual([]); expect(await Bun.file(join(f.directory, f.library.status.file + ".part")).exists()).toBe(false); await f.library.cancel();
});
test("pause/resume retains exact Range bytes; one download at a time; cancel removes partial", async () => {
  const f = await fixture({ slow: true }); await f.install(); await until(f.library, ["downloading"]); while (f.library.status.bytes < 2048) await Bun.sleep(5);
  await expect(f.install()).rejects.toThrow("one download"); const paused = await f.library.pause(); expect(paused.state).toBe("paused"); expect(paused.bytes).toBeGreaterThan(0); expect(paused.bytes).toBeLessThan(data.length);
  const part = join(f.directory, paused.file + ".part"), offset = Bun.file(part).size; expect(offset).toBe(paused.bytes);
  await f.library.resume(); await until(f.library, ["complete", "failed"]); expect(f.library.status.state).toBe("complete"); expect(f.calls.some(c => c.path === "/blob" && c.range === `bytes=${offset}-`)).toBe(true);
  await f.library.remove(f.library.status.file!, null); await f.install(); while (f.library.status.bytes < 1024) await Bun.sleep(5); await f.library.cancel(); expect(f.library.status.state).toBe("cancelled"); expect(await Bun.file(part).exists()).toBe(false); expect(await f.library.installed(null)).toEqual([]);
});
test("shutdown persists paused download and a new library resumes it", async () => {
  const f = await fixture({ slow: true }); await f.install(); while (f.library.status.bytes < 1024) await Bun.sleep(5); await f.library.close();
  const reopened = new ModelLibrary(f.directory, { fetch: f.get, freeDisk: async () => 10 * DISK_MARGIN }); cleanup.push(() => reopened.close()); expect(reopened.status.state).toBe("paused"); await reopened.resume(); await until(reopened, ["complete", "failed"]); expect(reopened.status.state).toBe("complete");
});
test("unsafe redirect is rejected before it reaches the network", async () => {
  const f = await fixture({ redirect: "https://evil.test/file" }); await f.install(); expect((await until(f.library)).error).toContain("Only HTTPS"); expect(f.calls.some(c => c.path === "/file")).toBe(false);
});
test("ignored Range restarts, bad Range fails, truncation resumes, and unexpected redirects are bounded", async () => {
  const f = await fixture(), entry = { file: "range.gguf", url: `https://huggingface.co/a/b/resolve/${revision}/range.gguf`, sizeBytes: data.length, sha256: hash };
  await writeFile(join(f.directory, entry.file + ".part"), data.subarray(0, 20));
  await expect(downloadModel(entry, f.directory, { fetch: (async () => new Response(data.subarray(20), { status: 206, headers: { "content-range": "bytes 0-1/2" } })) as unknown as typeof fetch })).rejects.toThrow("Content-Range");
  expect((await downloadModel(entry, f.directory, { fetch: (async () => new Response(data)) as unknown as typeof fetch })).sha256).toBe(hash);
  const get = (async () => new Response(null, { status: 302, headers: { location: "https://huggingface.co/loop" } })) as unknown as typeof fetch; await expect(hubFetch("https://huggingface.co/loop", {}, get, true)).rejects.toThrow("Too many");
});
async function runtimeFixture(scenario = "normal") {
  const f = await fixture(), binary = join(f.directory, "llama"), model = join(f.directory, "custom.gguf"); await writeFile(model, tinyGguf());
  await writeFile(binary, `#!/bin/sh\nexec '${process.execPath}' '${new URL("../fixtures/fake-llama.ts", import.meta.url).pathname}' --scenario '${scenario}' "$@"\n`); await chmod(binary, 0o755);
  const config = loadConfig({ NARRATOR_PROVIDER: "llama", NARRATOR_MODEL_PATH: model, LLAMA_SERVER_PATH: binary, NARRATOR_MODE: "model", NARRATOR_THREADS: "1", LOG_LEVEL: "error", DB_PATH: join(f.directory, "app.db") });
  let inspector = f.library;
  const runtime = new LlamaServer(config, { inspect: (path, signal) => inspector.inspect(path, signal), freeMemory: () => 10 * DISK_MARGIN, loadTimeoutMs: 1000 }); cleanup.push(() => runtime.close());
  const narrator = new Narrator(config, runtime, verificationContext); return { ...f, config, runtime, narrator, useLibrary(library: ModelLibrary) { inspector = library; } };
}
test("arbitrary GGUF runs on fake llama with unchanged evidence/claim verification and template fallback", async () => {
  const f = await runtimeFixture(); await f.runtime.ensureReady(new AbortController().signal); expect(f.runtime.state).toBe("ready");
  const packet = evidencePacketSchema.parse(await Bun.file(new URL("../fixtures/evidence/01-start.json", import.meta.url)).json());
  const events = []; for await (const e of f.narrator.explain(packet, { fen: packet.position.fen, type: "why_best", level: "beginner" }, new AbortController().signal)) events.push(e);
  expect(events.find(e => e.event === "claims")?.data).toBeTruthy(); expect(events.find(e => e.event === "done")?.data).toMatchObject({ mode: "model" });
  const broken = await runtimeFixture("load-crash"); await expect(broken.runtime.ensureReady(new AbortController().signal)).rejects.toThrow("Architecture minimum build is unknown"); expect(broken.runtime.state).toBe("template");
});
test("known architecture floor and insufficient RAM fail clearly before launching model", async () => {
  const f = await runtimeFixture(); const path = join(f.directory, "gemma-custom.gguf"); await writeFile(path, tinyGguf("gemma4"));
  const old = new LlamaServer({ ...f.config, NARRATOR_MODEL_PATH: path }, { freeMemory: () => 10 * DISK_MARGIN }); cleanup.push(() => old.close()); await expect(old.ensureReady(new AbortController().signal)).rejects.toThrow("b10287");
  const low = new LlamaServer(f.config, { freeMemory: () => 1 }); cleanup.push(() => low.close()); await expect(low.ensureReady(new AbortController().signal)).rejects.toThrow("Insufficient available RAM"); expect(low.state).toBe("template");
});
test("guarded HTTP routes expose installed/catalog, import, activate persist, run, SSE and deletion", async () => {
  const f = await runtimeFixture(), db = openDatabase(f.config.DB_PATH); cleanup.push(() => db.close()); const settings = new SettingsService(db, f.config); f.useLibrary(settings.library);
  settings.apply = async (next) => { await f.runtime.reconfigure(settings.modelPath(next)); f.narrator.setMode(next.narratorMode); };
  cleanup.push(() => settings.library.close());
  const routes = modelRoutes(settings, (method, handler) => withRequestLog(req => method === req.method ? handler(req) : new Response(null, { status: 405 }), createLogger("error")), f.narrator);
  const server = Bun.serve({ hostname: "127.0.0.1", port: 0, routes, fetch: () => new Response(null, { status: 404 }) }); cleanup.push(() => server.stop(true));
  const request = (path: string, body?: unknown, headers: Record<string, string> = { "X-Model-Manager": "1" }) => fetch(new URL(`/api/models${path}`, server.url), { headers: { ...headers, "content-type": "application/json" }, ...(body === undefined ? {} : { method: "POST", body: JSON.stringify(body) }) });
  for (const headers of [{}, { "X-Model-Manager": "1", origin: "https://evil.test" }, { "X-Model-Manager": "1", host: "evil.test" }]) expect((await request("/import", { path: f.config.NARRATOR_MODEL_PATH, mode: "reference" }, headers)).status).toBe(400);
  const view = await (await request("")).json(); expect(view.installed[0]).toMatchObject({ file: "custom.gguf", architecture: "llama" }); expect(view.catalog).toHaveLength(6);
  const { file } = await (await request("/import", { path: f.config.NARRATOR_MODEL_PATH, mode: "reference" })).json(); expect((await request("/activate", { file })).status).toBe(200); expect(new SettingsService(db, f.config).modelPath()).toBe(settings.modelPath());
  expect(await (await request("/run", {})).json()).toMatchObject({ state: "ready", error: null });
  await f.runtime.reconfigure(settings.modelPath()); await writeFile(f.config.NARRATOR_MODEL_PATH, tinyGguf("llama", "Changed"));
  expect(await (await request("/run", {})).json()).toMatchObject({ state: "template", error: expect.stringContaining("SHA-256 changed") });
  await writeFile(f.config.NARRATOR_MODEL_PATH, tinyGguf());
  expect(await (await request("/run", {})).json()).toMatchObject({ state: "ready", error: null });
  const controller = new AbortController(), response = await fetch(new URL("/api/models/download/events", server.url), { signal: controller.signal, headers: { "X-Model-Manager": "1" } }), stream = readSse(response)[Symbol.asyncIterator](); expect((await stream.next()).value?.event).toBe("progress"); controller.abort(); await stream.return?.(undefined);
  expect((await request("/delete", { file })).status).toBe(400); await settings.update({ narratorMode: "template" }); expect((await request("/delete", { file })).status).toBe(200); expect(await Bun.file(f.config.NARRATOR_MODEL_PATH).exists()).toBe(true);
  expect((await request("/install", { source: "catalog", file: "unknown.gguf", acceptLicense: false })).status).toBe(400);
});
