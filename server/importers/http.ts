import { AppError } from "../../shared/errors";
export const USER_AGENT = "TalkingStockfish/0.1 (+https://github.com/EncHawk/luna)";
export type Fetcher = (url: string, init: RequestInit) => Promise<Response>;
export async function upstreamText(url: string, accept: string, fetcher: Fetcher = fetch, signal?: AbortSignal): Promise<string> {
  try {
    signal?.throwIfAborted();
    const response = await fetcher(url, { headers: { Accept: accept, "User-Agent": USER_AGENT }, redirect: "error", signal: signal ? AbortSignal.any([signal, AbortSignal.timeout(30000)]) : AbortSignal.timeout(30000) });
    if (!response.ok) { await response.body?.cancel(); throw new AppError("upstream_error", `Import source returned HTTP ${response.status}`, { status: response.status, ...(response.status === 429 ? { retryAfter: 60 } : {}) }); }
    if (!response.body) throw new Error("Missing response body");
    const reader = response.body.getReader(); let text = "", size = 0; const decoder = new TextDecoder("utf-8", { fatal: true });
    try {
      while (true) {
        const { done, value } = await reader.read(); if (done) break;
        size += value.byteLength;
        if (size > 1024 * 1024) throw new AppError("upstream_error", "Import response exceeds 1 MB");
        text += decoder.decode(value, { stream: true });
      }
      return text + decoder.decode();
    } finally { await reader.cancel().catch(() => {}); reader.releaseLock(); }
  } catch (error) {
    if (signal?.aborted) throw new AppError("aborted", "Import cancelled");
    if (error instanceof AppError) throw error;
    throw new AppError("upstream_error", "Could not read import source");
  }
}
