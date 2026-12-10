import { mkdir, open, rename, rm, lstat } from "node:fs/promises";
import { resolve } from "node:path";
import { hashFile } from "./gguf";

export interface DownloadSource { file: string; sizeBytes: number; sha256?: string | null; url: string }
export const safeModelName = (name: string) => /^[A-Za-z0-9][A-Za-z0-9._-]{0,220}\.gguf$/i.test(name);
export function assertHubUrl(input: string, cdn = false) {
  const url = new URL(input);
  const allowed = url.hostname === "huggingface.co" || cdn && (/^cdn-lfs(?:-[a-z0-9-]+)?\.(?:huggingface\.co|hf\.co)$/.test(url.hostname) || url.hostname === "cas-bridge.xethub.hf.co");
  if (url.protocol !== "https:" || url.username || url.password || url.port || !allowed) throw new Error("Only HTTPS huggingface.co and its LFS CDN redirects are allowed");
}
export async function hubFetch(url: string, init: RequestInit = {}, get = fetch, cdn = false): Promise<Response> {
  for (let redirects = 0; redirects < 6; redirects++) {
    assertHubUrl(url, cdn && redirects > 0);
    const response = await get(url, { ...init, redirect: "manual" });
    if (![301, 302, 303, 307, 308].includes(response.status)) return response;
    const location = response.headers.get("location"); await response.body?.cancel();
    if (!location) throw new Error("Missing Hugging Face redirect location");
    url = new URL(location, url).href;
  }
  throw new Error("Too many Hugging Face redirects");
}
async function regularOrMissing(path: string) {
  const info = await lstat(path).catch((e: NodeJS.ErrnoException) => { if (e.code === "ENOENT") return null; throw e; });
  if (info && !info.isFile()) throw new Error("Model paths must be regular files, never symlinks");
  return info;
}
export async function downloadModel(entry: DownloadSource, directory: string, options: { signal?: AbortSignal; fetch?: typeof fetch | undefined; progress?: (bytes: number) => void; validate?: (path: string) => Promise<unknown> } = {}) {
  options.signal?.throwIfAborted();
  if (!safeModelName(entry.file) || !Number.isSafeInteger(entry.sizeBytes) || entry.sizeBytes <= 0) throw new Error("Invalid model filename or size");
  assertHubUrl(entry.url);
  const destination = resolve(directory, entry.file), partial = destination + ".part";
  await mkdir(directory, { recursive: true });
  if (await regularOrMissing(destination)) throw new Error("Model already exists; delete it explicitly before reinstalling");
  let offset = (await regularOrMissing(partial))?.size ?? 0;
  if (offset > entry.sizeBytes) throw new Error("Partial file exceeds model size; cancel this download");
  options.progress?.(offset);
  if (offset < entry.sizeBytes) {
    const response = await hubFetch(entry.url, { headers: offset ? { Range: `bytes=${offset}-` } : {}, ...(options.signal ? { signal: options.signal } : {}) }, options.fetch ?? fetch, true);
    if (!response.ok || !response.body) { await response.body?.cancel(); throw new Error(`Model download HTTP ${response.status}`); }
    if (response.status === 206) {
      const range = /^bytes (\d+)-(\d+)\/(\d+)$/.exec(response.headers.get("content-range") ?? "");
      if (!range || Number(range[1]) !== offset || Number(range[2]) !== entry.sizeBytes - 1 || Number(range[3]) !== entry.sizeBytes) { await response.body.cancel(); throw new Error("Invalid download Content-Range"); }
    } else if (response.status === 200) offset = 0;
    else { await response.body.cancel(); throw new Error("Unexpected download status"); }
    const file = await open(partial, offset ? "a" : "wx").catch(async error => {
      if (offset === 0 && (error as NodeJS.ErrnoException).code === "EEXIST") { await regularOrMissing(partial); return open(partial, "w"); } throw error;
    });
    const reader = response.body.getReader();
    let complete = false;
    try {
      while (true) {
        const { value: chunk, done } = await reader.read(); if (done) { complete = true; break; }
        options.signal?.throwIfAborted(); if (offset + chunk.byteLength > entry.sizeBytes) throw new Error("Download exceeds pinned model size");
        let written = 0;
        while (written < chunk.byteLength) { const result = await file.write(chunk, written, chunk.byteLength - written); if (!result.bytesWritten) throw new Error("Model file write stalled"); written += result.bytesWritten; }
        offset += chunk.byteLength; options.progress?.(offset);
      }
      await file.sync();
    } finally {
      // Bun 1.3.x native readers can throw on cancel/release after EOF; bytes still get hash-checked.
      if (!complete) { try { await reader.cancel(); } catch {} }
      try { reader.releaseLock(); } catch {} finally { await file.close(); }
    }
  }
  options.signal?.throwIfAborted();
  if (offset !== entry.sizeBytes) throw new Error(`Incomplete download: ${offset}/${entry.sizeBytes}; resume to continue`);
  let hash: string;
  try { hash = await hashFile(partial, options.signal); if (entry.sha256 && hash !== entry.sha256) throw new Error("Model SHA-256 mismatch"); await options.validate?.(partial); }
  catch (error) { if (!options.signal?.aborted) await rm(partial, { force: true }); throw error; }
  options.signal?.throwIfAborted(); await rename(partial, destination);
  return { path: destination, sha256: hash };
}
