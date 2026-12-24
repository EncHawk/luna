import { analysisProgressSchema, analysisResultSchema } from "../../shared/schemas";
import type { AnalysisProgress, AnalysisResult } from "../../shared/types";
import { ApiFailure } from "./client";

export async function* readSse(response: Response): AsyncGenerator<{ event: string; data: string }> {
  if (!response.body) throw new ApiFailure("bad_response", "Missing stream body");
  const reader = response.body.getReader(), decoder = new TextDecoder();
  let buffer = "", event = "message", data: string[] = [];
  try {
    while (true) {
      const { value, done } = await reader.read();
      buffer += decoder.decode(value, { stream: !done });
      let end: number;
      while ((end = buffer.indexOf("\n")) >= 0) {
        const line = buffer.slice(0, end).replace(/\r$/, ""); buffer = buffer.slice(end + 1);
        if (line === "") {
          if (data.length) yield { event, data: data.join("\n") };
          event = "message"; data = [];
        } else if (!line.startsWith(":")) {
          const colon = line.indexOf(":"), field = colon < 0 ? line : line.slice(0, colon);
          const text = colon < 0 ? "" : line.slice(colon + 1).replace(/^ /, "");
          if (field === "event") event = text;
          if (field === "data") data.push(text);
        }
      }
      if (done) break;
      if (buffer.length > 1024 * 1024) throw new ApiFailure("bad_response", "Oversized stream event");
    }
  } finally { await reader.cancel().catch(() => {}); reader.releaseLock(); }
}
export async function* analysisStream(fen: string, signal: AbortSignal, options: { depth?: number; multipv?: number } = {}): AsyncGenerator<AnalysisProgress | AnalysisResult> {
  const query = new URLSearchParams({ fen });
  if (options.depth !== undefined) query.set("depth", String(options.depth));
  if (options.multipv !== undefined) query.set("multipv", String(options.multipv));
  const response = await fetch(`/api/analyze/stream?${query}`, { signal });
  if (!response.ok) {
    const body = await response.json();
    throw new ApiFailure(body.error?.code ?? "bad_response", body.error?.message ?? "Analysis failed");
  }
  for await (const item of readSse(response)) {
    const data: unknown = JSON.parse(item.data);
    if (item.event === "error") {
      const body = data as { error?: { code?: string; message?: string } };
      throw new ApiFailure(body.error?.code ?? "bad_response", body.error?.message ?? "Analysis failed");
    }
    if (item.event === "progress") yield analysisProgressSchema.parse(data);
    if (item.event === "done") { yield analysisResultSchema.parse(data); return; }
  }
  throw new ApiFailure("bad_response", "Analysis stream ended before its result");
}
export const streams = { analysis: analysisStream };
