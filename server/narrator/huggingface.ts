import { z } from "zod";
import type { HubRepo } from "../../shared/model-library";
import { hubFetch } from "./download";

export function repoId(input: string): string {
  let id = input.trim();
  if (id.startsWith("https://")) {
    const url = new URL(id);
    if (url.hostname !== "huggingface.co" || url.port || url.username || url.password) throw new Error("Paste a huggingface.co model repository URL");
    id = url.pathname.split("/").filter(Boolean).slice(0, 2).join("/");
  }
  if (!/^[A-Za-z0-9][A-Za-z0-9._-]{0,95}\/[A-Za-z0-9][A-Za-z0-9._-]{0,95}$/.test(id) || id.split("/").some(v => v.includes(".."))) throw new Error("Use a Hugging Face owner/repository id");
  return id;
}
const infoSchema = z.object({ sha: z.string().regex(/^[a-f0-9]{40}$/), cardData: z.object({ license: z.union([z.string(), z.array(z.string())]).optional(), license_name: z.string().optional() }).passthrough().nullish(), siblings: z.array(z.object({ rfilename: z.string(), size: z.number().int().positive().optional(), lfs: z.object({ sha256: z.string().regex(/^[a-f0-9]{64}$/).optional(), size: z.number().int().positive().optional() }).passthrough().nullish() })) });
export async function listHubRepo(input: string, signal?: AbortSignal, get = fetch, revision?: string): Promise<HubRepo> {
  const repo = repoId(input);
  if (revision && !/^[a-f0-9]{40}$/.test(revision)) throw new Error("Invalid repository revision");
  const response = await hubFetch(`https://huggingface.co/api/models/${repo}${revision ? `/revision/${revision}` : ""}?blobs=true`, { signal: AbortSignal.any([...(signal ? [signal] : []), AbortSignal.timeout(30000)]) }, get);
  if (!response.ok) { await response.body?.cancel(); throw new Error(`Hugging Face listing HTTP ${response.status}; private/gated repos need a public accessible file`); }
  // Bound metadata as well as file bodies: a remote repo is untrusted input.
  const reader = response.body!.getReader(), chunks: Uint8Array[] = []; let size = 0;
  try { while (true) { const { value, done } = await reader.read(); if (done) break; size += value.byteLength; if (size > 4 * 1024 * 1024) throw new Error("Repository metadata exceeds 4 MiB"); chunks.push(value); } }
  finally { try { await reader.cancel(); } catch {} reader.releaseLock(); }
  const info = infoSchema.parse(JSON.parse(Buffer.concat(chunks).toString()));
  if (revision && info.sha !== revision) throw new Error("Repository revision changed");
  const license = info.cardData?.license_name ?? (Array.isArray(info.cardData?.license) ? info.cardData.license.join(", ") : info.cardData?.license) ?? "Unknown; review the repository licence before accepting";
  const files = info.siblings.filter(s => /\.gguf$/i.test(s.rfilename) && !s.rfilename.split("/").some(p => !p || p === "." || p === ".." || p.includes("\\"))).map(s => ({ file: s.rfilename.split("/").at(-1)!, path: s.rfilename, sizeBytes: s.lfs?.size ?? s.size ?? 0, sha256: s.lfs?.sha256 ?? null })).filter(s => Number.isSafeInteger(s.sizeBytes) && s.sizeBytes > 0);
  return { repo, revision: info.sha, license, url: `https://huggingface.co/${repo}`, files };
}
export const hubResolveUrl = (repo: string, revision: string, path: string) => `https://huggingface.co/${repo}/resolve/${revision}/${path.split("/").map(encodeURIComponent).join("/")}`;
