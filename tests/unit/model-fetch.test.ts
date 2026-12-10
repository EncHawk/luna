import { afterEach, expect, test } from "bun:test";
import { mkdtempSync, rmSync } from "node:fs";
import { join } from "node:path";
import { tmpdir } from "node:os";
import { fetchModel } from "../../scripts/fetch-models";
import { checkModelFile, llamaBuild, modelEntrySchema, readManifest, type ModelEntry } from "../../server/narrator/models";
const dirs: string[] = [];
afterEach(() => { for (const d of dirs.splice(0)) rmSync(d, { recursive: true, force: true }); });
const dir = () => { const d = mkdtempSync(join(tmpdir(), "luna-fetch-")); dirs.push(d); return d; };
const data = "fake GGUF test bytes";
const entry: ModelEntry = { name: "test", file: "test.gguf", sizeBytes: data.length, sha256: new Bun.CryptoHasher("sha256").update(data).digest("hex"), quantization: "fixture", license: "test", minLlamaCpp: "b8110", promptVersion: "narrator.v1", url: `https://huggingface.co/test/test/resolve/${"a".repeat(40)}/test.gguf` };
const response = (text = data, status = 200, headers = {}) => (async () => new Response(text, { status, headers })) as unknown as typeof fetch;
test("manifest pins immutable URLs, sizes, hashes, licences and portable filenames", async () => {
  const entries = await readManifest(); expect(entries.length).toBe(6); expect(new Set(entries.map(e => e.file)).size).toBe(6);
  for (const value of ["../test.gguf", "/tmp/test.gguf", "test/other.gguf"]) expect(modelEntrySchema.safeParse({ ...entry, file: value }).success).toBe(false);
  for (const url of ["http://huggingface.co/test/test", "https://evil.com/resolve/main/test", "https://huggingface.co/test/test/resolve/main/test.gguf"]) expect(modelEntrySchema.safeParse({ ...entry, url }).success).toBe(false);
});
test("fetch atomically publishes only a size/hash-verified complete file", async () => {
  const d = dir(), path = await fetchModel(entry, d, { fetch: response() });
  expect(await Bun.file(path).text()).toBe(data); expect(await checkModelFile(entry, path)).toBe(entry.sha256); expect(await Bun.file(path + ".part").exists()).toBe(false);
  expect(await fetchModel(entry, d, { fetch: (() => { throw new Error("No fetch expected"); }) as unknown as typeof fetch })).toBe(path);
});
test("fetch resumes exact byte ranges", async () => {
  const d = dir(), part = join(d, "test.gguf.part"); await Bun.write(part, data.slice(0, 5));
  const get = (async (_: unknown, options: RequestInit) => { expect(options.headers).toEqual({ Range: "bytes=5-" }); return new Response(data.slice(5), { status: 206, headers: { "Content-Range": `bytes 5-${data.length - 1}/${data.length}` } }); }) as unknown as typeof fetch;
  expect(await Bun.file(await fetchModel(entry, d, { fetch: get })).text()).toBe(data);
});
test("ignored Range restarts rather than appending a duplicate file", async () => {
  const d = dir(); await Bun.write(join(d, "test.gguf.part"), "fake");
  expect(await Bun.file(await fetchModel(entry, d, { fetch: response() })).text()).toBe(data);
});
test("bad range, HTTP failures and oversized payload never publish weights", async () => {
  for (const get of [response(data, 206, { "Content-Range": "bytes 5-9/100" }), response("bad", 500), response(data + "oversize")]) {
    const d = dir(); await expect(fetchModel(entry, d, { fetch: get })).rejects.toThrow(); expect(await Bun.file(join(d, entry.file)).exists()).toBe(false);
  }
});
test("truncated download is retained for resume and corrupt full data is removed", async () => {
  const d = dir(); await expect(fetchModel(entry, d, { fetch: response(data.slice(0, 5)) })).rejects.toThrow("Incomplete"); expect(await Bun.file(join(d, "test.gguf.part")).size).toBe(5);
  const corrupt = dir(); await expect(fetchModel(entry, corrupt, { fetch: response("X".repeat(data.length)) })).rejects.toThrow("SHA-256"); expect(await Bun.file(join(corrupt, "test.gguf.part")).exists()).toBe(false);
});
test("completed partial can be verified and renamed without another fetch", async () => {
  const d = dir(); await Bun.write(join(d, "test.gguf.part"), data);
  expect(await Bun.file(await fetchModel(entry, d, { fetch: (() => { throw new Error("No fetch expected"); }) as unknown as typeof fetch })).text()).toBe(data);
});
test("aborted fetch publishes nothing", async () => {
  const d = dir(), c = new AbortController(); c.abort();
  await expect(fetchModel(entry, d, { signal: c.signal, fetch: response() })).rejects.toBeDefined(); expect(await Bun.file(join(d, "test.gguf")).exists()).toBe(false);
});
test("a native reader release failure after EOF does not discard hash-verified bytes", async () => {
  const result = new Response(data), reader = result.body!.getReader();
  Object.defineProperty(result.body, "getReader", { value: () => reader });
  Object.defineProperty(reader, "releaseLock", { value: () => { throw new TypeError("native reader cleanup failure"); } });
  const path = await fetchModel(entry, dir(), { fetch: (async () => result) as unknown as typeof fetch });
  expect(await Bun.file(path).text()).toBe(data); expect(await checkModelFile(entry, path)).toBe(entry.sha256);
});
test("llama build parsing supports installed stdout and b-prefixed versions", () => {
  expect(llamaBuild("version: 8110 (237958db3)\nbuilt with AppleClang")).toBe(8110); expect(llamaBuild("llama.cpp b8110")).toBe(8110); expect(() => llamaBuild("unknown")).toThrow();
});
