import { readFileSync, lstatSync } from "node:fs";
import { copyFile, lstat, mkdir, readdir, realpath, rename, rm, stat, statfs } from "node:fs/promises";
import { basename, isAbsolute, join, resolve } from "node:path";
import { z } from "zod";
import type { DownloadStatus, InstalledModel } from "../../shared/model-library";
import { architectureFloor, hashFile, readGguf } from "./gguf";
import { downloadModel, safeModelName, type DownloadSource } from "./download";
import { hubResolveUrl, listHubRepo } from "./huggingface";
import { inspectModel, readManifest } from "./models";

const recordSchema = z.object({ path: z.string().optional(), source: z.string(), license: z.string(), sha256: z.string().regex(/^[a-f0-9]{64}$/), verified: z.boolean(), size: z.number(), mtime: z.number(), minLlamaCpp: z.string().nullable() });
const registrySchema = z.record(z.string().refine(safeModelName), recordSchema);
type RecordEntry = z.infer<typeof recordSchema>;
const transferSchema = z.object({ file: z.string().refine(safeModelName), sizeBytes: z.number().int().positive().safe(), sha256: z.string().regex(/^[a-f0-9]{64}$/).nullable(), url: z.string(), source: z.string(), license: z.string(), minLlamaCpp: z.string().nullable() });
type Transfer = z.infer<typeof transferSchema>;
export const DISK_MARGIN = 1024 ** 3;
export class ModelLibrary {
  readonly directory: string;
  private records: Record<string, RecordEntry> = {};
  private cache = new Map<string, { size: number; mtime: number; info: Awaited<ReturnType<typeof readGguf>> }>();
  private transfer: Transfer | null = null;
  private controller: AbortController | undefined;
  private work: Promise<void> | undefined;
  private mutating = false;
  private closed = false;
  private listeners = new Set<(status: DownloadStatus) => void>();
  status: DownloadStatus = { state: "idle", file: null, bytes: 0, total: 0, speed: 0, eta: null, error: null };
  constructor(directory: string, private readonly dependencies: { fetch?: typeof fetch; freeDisk?: (path: string) => Promise<number> } = {}) {
    this.directory = resolve(directory);
    try { this.records = registrySchema.parse(JSON.parse(readFileSync(join(this.directory, ".narrator-models.json"), "utf8"))); } catch { /* Files without provenance remain visible and unchecked. */ }
    try {
      this.transfer = transferSchema.parse(JSON.parse(readFileSync(join(this.directory, ".narrator-download.json"), "utf8")));
      const partial = lstatSync(join(this.directory, this.transfer.file + ".part"), { throwIfNoEntry: false });
      this.status = { ...this.status, state: "paused", file: this.transfer.file, total: this.transfer.sizeBytes, bytes: partial?.isFile() ? Math.min(partial.size, this.transfer.sizeBytes) : 0 };
    } catch { /* No resumable download. */ }
  }
  path(file: string) {
    if (!safeModelName(file)) throw new Error("Invalid model filename");
    const reference = this.records[file]?.path;
    if (reference && (!isAbsolute(reference) || !/\.gguf$/i.test(reference))) throw new Error("Invalid model reference");
    return reference ?? join(this.directory, file);
  }
  private async regular(path: string) {
    const info = await lstat(path); if (!info.isFile()) throw new Error("Use a regular GGUF file, never a symlink or directory"); return info;
  }
  private async writeJson(name: string, value: unknown) {
    await mkdir(this.directory, { recursive: true });
    const path = join(this.directory, name), temporary = path + ".tmp";
    // Atomic metadata updates; refuse symlinks at write boundaries.
    for (const target of [path, temporary]) { const s = await lstat(target).catch(() => null); if (s && !s.isFile()) throw new Error("Unsafe model metadata path"); }
    await Bun.write(temporary, JSON.stringify(value, null, 2)); await rename(temporary, path);
  }
  private save() { return this.writeJson(".narrator-models.json", this.records); }
  private emit(patch: Partial<DownloadStatus>) { this.status = { ...this.status, ...patch }; for (const listener of this.listeners) listener({ ...this.status }); }
  subscribe(listener: (status: DownloadStatus) => void) { this.listeners.add(listener); listener({ ...this.status }); return () => { this.listeners.delete(listener); }; }
  private async disk(size: number) {
    await mkdir(this.directory, { recursive: true });
    const free = await (this.dependencies.freeDisk ?? (async path => { const s = await statfs(path); return s.bavail * s.bsize; }))(this.directory);
    if (!Number.isFinite(free) || free < size + DISK_MARGIN) throw new Error(`Not enough free disk space: ${Math.floor(free)} bytes available; need ${size + DISK_MARGIN} (${size} bytes plus 1 GiB safety margin). Free disk space before installing.`);
  }
  async installed(activePath: string | null): Promise<InstalledModel[]> {
    const active = activePath ? await realpath(activePath).catch(() => null) : null;
    const names = await readdir(this.directory).catch((e: NodeJS.ErrnoException) => { if (e.code === "ENOENT") return []; throw e; });
    const manifest = await readManifest(), files = [...new Set([...names.filter(s => /\.gguf$/i.test(s)), ...Object.keys(this.records).filter(s => this.records[s]?.path)])];
    const result: InstalledModel[] = [];
    for (const file of files.sort()) {
      const record = this.records[file], pinned = manifest.find(e => e.file === file);
      let size = 0, mtime = 0, error: string | null = null, metadata: Awaited<ReturnType<typeof readGguf>> | null = null;
      const path = safeModelName(file) ? this.path(file) : join(this.directory, file);
      try {
        const info = await this.regular(path); size = info.size; mtime = info.mtimeMs;
        const cached = this.cache.get(path);
        metadata = cached?.size === size && cached.mtime === mtime ? cached.info : await readGguf(path);
        this.cache.set(path, { size, mtime, info: metadata });
      } catch (e) { error = e instanceof Error ? e.message : String(e); }
      result.push({ file, path, name: metadata?.name || file, sizeBytes: size, quantization: metadata?.quantization ?? "unknown", architecture: metadata?.architecture ?? "unknown", contextLength: metadata?.contextLength ?? null,
        source: record?.source ?? (pinned ? pinned.url : metadata?.source ?? "Local file"), license: record?.license ?? pinned?.license ?? metadata?.license ?? "Unknown", minLlamaCpp: record?.minLlamaCpp ?? pinned?.minLlamaCpp ?? architectureFloor(metadata?.architecture ?? ""),
        hashStatus: record ? record.size !== size || record.mtime !== mtime ? "changed" : record.verified ? "verified" : "unverified source" : "not checked", sha256: record?.sha256 ?? null, active: active !== null && await realpath(path).catch(() => null) === active, reference: Boolean(record?.path), error: !safeModelName(file) ? "Rename to a portable GGUF filename before activation" : error });
    }
    return result;
  }
  async validateSelection(file: string) { const path = this.path(file); await this.regular(path); return path; }
  async inspect(path: string, signal?: AbortSignal) {
    await this.regular(path);
    const result = await inspectModel(path, signal);
    const actual = await realpath(path);
    let record: RecordEntry | undefined;
    for (const file of Object.keys(this.records)) if (await realpath(this.path(file)).catch(() => "") === actual) { record = this.records[file]; break; }
    if (record && result.hash !== record.sha256) throw new Error("Model SHA-256 changed since import/install; reimport or reinstall before loading");
    if (record) { const info = await this.regular(path); if (record.size !== info.size || record.mtime !== info.mtimeMs) { record.size = info.size; record.mtime = info.mtimeMs; await this.save(); } }
    if (!record && path.startsWith(this.directory + "/")) {
      const info = await this.regular(path), pinned = (await readManifest()).find(e => e.file === basename(path));
      this.records[basename(path)] = { source: pinned?.url ?? "Local file", license: pinned?.license ?? (await readGguf(path)).license, sha256: result.hash, verified: Boolean(pinned), size: info.size, mtime: info.mtimeMs, minLlamaCpp: result.minLlamaCpp }; await this.save();
    }
    return { ...result, minLlamaCpp: record?.minLlamaCpp ?? result.minLlamaCpp };
  }
  async importLocal(input: { path: string; mode: "reference" | "copy" }) {
    if (this.closed) throw new Error("Model library is closed");
    if (this.work || this.mutating) throw new Error("Wait for the current model operation to finish");
    this.mutating = true;
    try {
      if (!isAbsolute(input.path) || !/\.gguf$/i.test(input.path)) throw new Error("Import requires an absolute path to an existing .gguf");
      const path = await realpath(input.path), info = await this.regular(path), metadata = await readGguf(path);
      const portable = basename(path).replace(/\.gguf$/i, "").replace(/[^A-Za-z0-9._-]/g, "_").slice(0, 190);
      const file = input.mode === "reference" ? `ref-${new Bun.CryptoHasher("sha256").update(path).digest("hex").slice(0, 16)}.gguf` : `${/^[A-Za-z0-9]/.test(portable) ? "" : "model-"}${portable}.gguf`;
      if (!safeModelName(file)) throw new Error("Rename the local file to a portable GGUF filename first");
      if (input.mode === "copy") await this.disk(info.size);
      const pinned = (await readManifest()).find(e => e.file === basename(path)), hash = await hashFile(path);
      if (pinned && (info.size !== pinned.sizeBytes || hash !== pinned.sha256)) throw new Error("Local model does not match its pinned size/SHA-256");
      let destination = path;
      if (input.mode === "copy") {
        destination = join(this.directory, file);
        await copyFile(path, destination, 1); // COPYFILE_EXCL: never overwrite an installed model.
      }
      const final = await this.regular(destination);
      this.records[file] = { ...(input.mode === "reference" ? { path } : {}), source: `Local ${input.mode}: ${path}`, license: pinned?.license ?? metadata.license, sha256: hash, verified: Boolean(pinned), size: final.size, mtime: final.mtimeMs, minLlamaCpp: pinned?.minLlamaCpp ?? architectureFloor(metadata.architecture) };
      await this.save(); return file;
    } finally { this.mutating = false; }
  }
  async remove(file: string, activePath: string | null) {
    if (this.work || this.mutating || this.transfer?.file === file) throw new Error("Finish or cancel the current model operation first");
    this.mutating = true;
    try {
      const path = this.path(file);
      if (activePath && await realpath(path).catch(() => null) === await realpath(activePath).catch(() => "")) throw new Error("Switch to template mode or activate another model before deleting this model");
      if (!this.records[file]?.path) { await this.regular(path); await rm(path); }
      delete this.records[file]; this.cache.delete(path); await this.save();
    } finally { this.mutating = false; }
  }
  async install(input: { source: "catalog"; file: string; acceptLicense: true } | { source: "hf"; repo: string; revision: string; path: string; acceptLicense: true }) {
    if (this.closed) throw new Error("Model library is closed");
    if (this.work || this.mutating || this.transfer) throw new Error("Only one download at a time; resume or cancel the current download");
    if (input.acceptLicense !== true) throw new Error("Accept this model's licence before downloading");
    this.mutating = true;
    try {
      let transfer: Transfer;
      if (input.source === "catalog") {
        const entry = (await readManifest()).find(e => e.file === input.file); if (!entry) throw new Error("Unknown catalog model");
        transfer = { ...entry, source: entry.url };
      } else {
        const repo = await listHubRepo(input.repo, undefined, this.dependencies.fetch, input.revision), entry = repo.files.find(f => f.path === input.path);
        if (!entry) throw new Error("Choose a listed GGUF file from this repository revision");
        const name = entry.file.replace(/[^A-Za-z0-9._-]/g, "_").slice(-120).replace(/\.gguf$/i, ".gguf");
        const file = `${repo.repo.replace(/[^A-Za-z0-9-]/g, "_").slice(0, 64)}--${repo.revision.slice(0, 8)}--${name}`;
        transfer = { file, sizeBytes: entry.sizeBytes, sha256: entry.sha256, url: hubResolveUrl(repo.repo, repo.revision, entry.path), source: `${repo.url}/tree/${repo.revision}`, license: repo.license, minLlamaCpp: null };
      }
      transfer = transferSchema.parse(transfer);
      if (await Bun.file(join(this.directory, transfer.file)).exists()) throw new Error("This model is already installed");
      await this.disk(transfer.sizeBytes); if (this.closed) throw new Error("Model library is closed"); this.transfer = transfer;
      await this.writeJson(".narrator-download.json", transfer); this.begin(); return { ...this.status };
    } finally { this.mutating = false; }
  }
  private begin() {
    if (this.closed) throw new Error("Model library is closed");
    const transfer = this.transfer!; const controller = new AbortController(); this.controller = controller;
    const started = performance.now(); let initial: number | null = null, lastNotice = 0;
    this.emit({ state: "downloading", file: transfer.file, bytes: 0, total: transfer.sizeBytes, speed: 0, eta: null, error: null });
    this.work = (async () => {
      try {
        const result = await downloadModel(transfer as DownloadSource, this.directory, { signal: controller.signal, fetch: this.dependencies.fetch, validate: readGguf, progress: bytes => {
          const first = initial === null, now = performance.now(); initial ??= bytes;
          const speed = (bytes - initial) / Math.max((now - started) / 1000, .001);
          const patch: Partial<DownloadStatus> = { state: bytes === transfer.sizeBytes ? "verifying" : "downloading", bytes, speed, eta: speed > 0 ? (transfer.sizeBytes - bytes) / speed : null };
          if (first || now - lastNotice >= 200 || bytes === transfer.sizeBytes) { lastNotice = now; this.emit(patch); }
          else this.status = { ...this.status, ...patch };
        } });
        const info = await stat(result.path);
        this.records[transfer.file] = { source: transfer.source, license: transfer.license, sha256: result.sha256, verified: Boolean(transfer.sha256), size: info.size, mtime: info.mtimeMs, minLlamaCpp: transfer.minLlamaCpp };
        await this.save(); this.transfer = null; await rm(join(this.directory, ".narrator-download.json"), { force: true }); this.emit({ state: "complete", speed: 0, eta: 0 });
      } catch (error) {
        this.emit({ state: controller.signal.aborted ? "paused" : "failed", speed: 0, eta: null, error: controller.signal.aborted ? null : error instanceof Error ? error.message : String(error) });
      } finally { this.controller = undefined; this.work = undefined; }
    })();
  }
  async pause() { this.controller?.abort(); await this.work; return { ...this.status }; }
  async resume() {
    if (this.closed) throw new Error("Model library is closed");
    if (this.work || this.mutating || !this.transfer) throw new Error("No paused download to resume");
    this.mutating = true;
    try { const partial = await lstat(join(this.directory, this.transfer.file + ".part")).catch(() => null); await this.disk(Math.max(0, this.transfer.sizeBytes - (partial?.size ?? 0))); this.begin(); return { ...this.status }; }
    finally { this.mutating = false; }
  }
  async cancel() {
    if (this.mutating) throw new Error("Wait for the current model operation to finish");
    this.mutating = true;
    try {
      await this.pause(); if (this.transfer) await rm(join(this.directory, this.transfer.file + ".part"), { force: true });
      this.transfer = null; await rm(join(this.directory, ".narrator-download.json"), { force: true }); this.emit({ state: "cancelled", speed: 0, eta: null }); return { ...this.status };
    } finally { this.mutating = false; }
  }
  async close() { this.closed = true; await this.pause(); this.listeners.clear(); }
}
