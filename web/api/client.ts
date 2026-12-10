import type { z } from "zod";
import { humanLikeSchema, evidencePacketSchema, fenImportResultSchema, healthSchema, openingSchema, pgnTreeSchema, positionViewSchema } from "../../shared/schemas";
import type { EvidenceRequest, PositionRequest } from "../../shared/types";

export class ApiFailure extends Error {
  constructor(public readonly code: string, message: string, public readonly details: Record<string, unknown> = {}) { super(message); }
}
export async function request<T>(path: string, schema: z.ZodType<T>, signal?: AbortSignal, body?: unknown, method = "POST"): Promise<T> {
  const response = await fetch(path, {
    ...(signal ? { signal } : {}),
    ...(body === undefined ? {} : { method, headers: { "Content-Type": "application/json" }, body: JSON.stringify(body) }),
  });
  const data = await response.json();
  if (!response.ok) throw new ApiFailure(data.error?.code ?? "bad_response", data.error?.message ?? "Request failed", data.error?.details ?? {});
  return schema.parse(data);
}
export const api = {
  humanlike: (fen: string, rating: number, signal?: AbortSignal) => request(`/api/humanlike?${new URLSearchParams({ fen, rating: String(rating) })}`, humanLikeSchema, signal),
  evidence: (body: EvidenceRequest, signal?: AbortSignal) => request("/api/evidence", evidencePacketSchema, signal, body),
  position: (body: PositionRequest, signal?: AbortSignal) => request("/api/position", positionViewSchema, signal, body),
  importFen: (input: string, signal?: AbortSignal) => request("/api/import/fen", fenImportResultSchema, signal, { input }),
  pgnTree: (pgn: string, signal?: AbortSignal) => request("/api/pgn/tree", pgnTreeSchema, signal, { pgn }),
  opening: (fens: string[], signal?: AbortSignal) => request("/api/opening", openingSchema, signal, { fens }),
  // Health's 503 is a valid diagnostic response, so parse it too.
  health: async () => healthSchema.parse(await (await fetch("/api/health")).json()),
};
