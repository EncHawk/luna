import { afterEach, expect, test } from "bun:test";
import { mkdtemp, rm, symlink, writeFile, realpath } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { tinyGguf } from "../fixtures/gguf";
import { readGguf } from "../../server/narrator/gguf";
import { DISK_MARGIN, ModelLibrary } from "../../server/narrator/library";
import { assertHubUrl, downloadModel } from "../../server/narrator/download";
import { repoId } from "../../server/narrator/huggingface";
import { modelInstallSchema } from "../../shared/model-library";
import { requireLocalModelRequest } from "../../server/http/model-routes";
const dirs: string[] = [];
const dir = async () => { const d = await mkdtemp(join(tmpdir(), "luna-model-library-")); dirs.push(d); return d; };
afterEach(async () => { for (const d of dirs.splice(0)) await rm(d, { recursive: true, force: true }); });
test("GGUF reads header name, architecture, quant, context and licence without tensors", async () => {
  const p = join(await dir(), "model.gguf"); await writeFile(p, tinyGguf());
  expect(await readGguf(p)).toMatchObject({ name: "Tiny fixture", architecture: "llama", quantization: "Q4_K_M", contextLength: 32768, license: "apache-2.0" });
  for (const bytes of [Buffer.from("not gguf"), tinyGguf().subarray(0, 100), Buffer.from("GGUF\x01\x00\x00\x00")]) { await writeFile(p, bytes); await expect(readGguf(p)).rejects.toThrow(); }
});
test("GGUF rejects oversized metadata, unknown value types and nested arrays", async () => {
  const p = join(await dir(), "bad.gguf"), data = tinyGguf();
  for (const change of [(b: Buffer) => b.writeBigUInt64LE(100001n, 16), (b: Buffer) => b.writeBigUInt64LE(2n ** 60n, 24), (b: Buffer) => b.writeUInt32LE(99, 44)]) {
    const b = Buffer.from(data); change(b); await writeFile(p, b); await expect(readGguf(p)).rejects.toThrow();
  }
});
test("installed list includes all regular GGUFs and flags invalid files and symlinks", async () => {
  const d = await dir(); await writeFile(join(d, "other.gguf"), tinyGguf("qwen2", "Other")); await writeFile(join(d, "invalid.gguf"), "garbage"); await symlink(join(d, "other.gguf"), join(d, "link.gguf"));
  const library = new ModelLibrary(d), models = await library.installed(join(d, "other.gguf"));
  expect(models).toHaveLength(3); expect(models.find(m => m.file === "other.gguf")).toMatchObject({ active: true, hashStatus: "not checked", architecture: "qwen2" }); expect(models.find(m => m.file === "link.gguf")!.error).toContain("symlink"); expect(models.find(m => m.file === "invalid.gguf")!.error).toBeTruthy();
  for (const file of ["../escape.gguf", "/tmp/escape.gguf", "a/b.gguf"]) expect(() => library.path(file)).toThrow();
});
test("reference import persists without copying; removal never deletes the original", async () => {
  const d = await dir(), outside = join(await dir(), "outside.gguf"); await writeFile(outside, tinyGguf());
  const library = new ModelLibrary(d), file = await library.importLocal({ path: outside, mode: "reference" });
  const canonical = await realpath(outside); expect(library.path(file)).toBe(canonical); const reopened = new ModelLibrary(d); expect(reopened.path(file)).toBe(canonical);
  expect((await reopened.installed(canonical))[0]).toMatchObject({ reference: true, hashStatus: "unverified source", active: true });
  await expect(reopened.remove(file, canonical)).rejects.toThrow("template"); await reopened.remove(file, null); expect(await Bun.file(outside).exists()).toBe(true); expect(await new ModelLibrary(d).installed(null)).toEqual([]);
});
test("copy import checks disk, never overwrites files, and delete frees owned files", async () => {
  const d = await dir(), outside = join(await dir(), "outside.gguf"); await writeFile(outside, tinyGguf());
  const full = new ModelLibrary(d, { freeDisk: async () => DISK_MARGIN }); await expect(full.importLocal({ path: outside, mode: "copy" })).rejects.toThrow("free disk"); expect(await Bun.file(join(d, "outside.gguf")).exists()).toBe(false);
  const library = new ModelLibrary(d, { freeDisk: async () => 10 * DISK_MARGIN }); const file = await library.importLocal({ path: outside, mode: "copy" }); expect(library.path(file)).toBe(join(d, file)); await expect(library.importLocal({ path: outside, mode: "copy" })).rejects.toThrow();
  await library.remove(file, null); expect(await Bun.file(join(d, file)).exists()).toBe(false); expect(await Bun.file(outside).exists()).toBe(true);
  await expect(library.importLocal({ path: "relative.gguf", mode: "reference" })).rejects.toThrow("absolute");
});
test("changed imported bytes fail hash check before any load", async () => {
  const library = new ModelLibrary(await dir()), path = join(await dir(), "outside.gguf"); await writeFile(path, tinyGguf()); await library.importLocal({ path, mode: "reference" }); await writeFile(path, tinyGguf("llama", "Changed"));
  expect((await library.installed(null))[0]!.hashStatus).toBe("changed"); await expect(library.inspect(path)).rejects.toThrow("SHA-256 changed");
});
test("an active reference also protects the original directory file from deletion", async () => {
  const d = await dir(), path = join(d, "local.gguf"); await writeFile(path, tinyGguf());
  const library = new ModelLibrary(d), ref = await library.importLocal({ path, mode: "reference" });
  expect((await library.installed(library.path(ref))).every(m => m.active)).toBe(true);
  await expect(library.remove("local.gguf", library.path(ref))).rejects.toThrow("template"); expect(await Bun.file(path).exists()).toBe(true);
});
test("Hugging Face repo ids and redirects reject non-HF, credentials, ports and traversal", () => {
  expect(repoId("https://huggingface.co/owner/repo/tree/main")).toBe("owner/repo"); expect(repoId("owner/repo")).toBe("owner/repo");
  for (const id of ["http://huggingface.co/a/b", "https://evil.com/a/b", "a/../b", "a/b/c", "https://user@huggingface.co/a/b"]) expect(() => repoId(id)).toThrow();
  for (const url of ["http://huggingface.co/a", "https://huggingface.co.evil.com/a", "https://evil.hf.co/a", "https://huggingface.co:444/a", "https://a@huggingface.co/a", "https://127.0.0.1/a"]) expect(() => assertHubUrl(url, true)).toThrow();
  for (const url of ["https://huggingface.co/a", "https://cdn-lfs.huggingface.co/a", "https://cdn-lfs-us-1.hf.co/a", "https://cas-bridge.xethub.hf.co/a"]) expect(() => assertHubUrl(url, true)).not.toThrow();
  expect(modelInstallSchema.safeParse({ source: "catalog", file: "model.gguf", acceptLicense: false }).success).toBe(false);
});
test("model routes require same origin/Host and a custom CSRF header", () => {
  const request = (headers: Record<string, string>, url = "http://127.0.0.1:3000/api/models/install") => new Request(url, { headers: { host: "127.0.0.1:3000", "x-model-manager": "1", ...headers } });
  expect(() => requireLocalModelRequest(request({ origin: "http://127.0.0.1:3000" }))).not.toThrow(); expect(() => requireLocalModelRequest(request({}))).not.toThrow();
  for (const headers of [{ origin: "https://random.site" }, { origin: "null" }, { host: "evil.com" }, { "x-model-manager": "" }, { "sec-fetch-site": "cross-site" }]) expect(() => requireLocalModelRequest(request(headers))).toThrow("same-origin");
  expect(() => requireLocalModelRequest(request({}, "http://evil.com/api/models/install"))).toThrow();
});
test("downloader rejects symlink destinations and partials", async () => {
  const d = await dir(), outside = join(await dir(), "file"); await writeFile(outside, "outside"); await symlink(outside, join(d, "test.gguf.part"));
  await expect(downloadModel({ file: "test.gguf", sizeBytes: 10, url: "https://huggingface.co/a/b/resolve/main/test.gguf" }, d)).rejects.toThrow("symlinks"); expect(await Bun.file(outside).text()).toBe("outside");
});
test("a closed library cannot start or resume downloads", async () => {
  let fetched = false;
  const library = new ModelLibrary(await dir(), { fetch: (async () => { fetched = true; throw new Error("No network"); }) as unknown as typeof fetch }); await library.close();
  await expect(library.install({ source: "catalog", file: "LFM2.5-350M-Q4_K_M.gguf", acceptLicense: true })).rejects.toThrow("closed");
  await expect(library.resume()).rejects.toThrow("closed"); expect(fetched).toBe(false);
});
