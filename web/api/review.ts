import { z } from "zod";
import { gameSchema, gameSummarySchema, okSchema, reviewSchema, reviewStartedSchema, reviewPlySchema, reviewProgressSchema } from "../../shared/schemas";
import type { ReviewRequest } from "../../shared/types";
import { request, ApiFailure } from "./client";
import { readSse } from "./stream";
export const reviewApi = {
  importPgn: (pgn: string, side?: "w" | "b", signal?: AbortSignal) => request("/api/import/pgn", z.array(gameSummarySchema), signal, { pgn, ...(side ? { side } : {}) }),
  importLichess: (body: { username?: string; game?: string; max?: number; side?: "w" | "b" }, signal?: AbortSignal) => request("/api/import/lichess", z.array(gameSummarySchema), signal, body),
  importChesscom: (body: { username: string; year: number; month: number; side?: "w" | "b" }, signal?: AbortSignal) => request("/api/import/chesscom", z.array(gameSummarySchema), signal, body),
  games: (signal?: AbortSignal) => request("/api/games", z.array(gameSummarySchema), signal),
  game: (id: string, signal?: AbortSignal) => request(`/api/games/${encodeURIComponent(id)}`, gameSchema, signal),
  start: (body: Partial<ReviewRequest>, signal?: AbortSignal) => request("/api/reviews", reviewStartedSchema, signal, body),
  get: (id: string, signal?: AbortSignal) => request(`/api/reviews/${encodeURIComponent(id)}`, reviewSchema, signal),
  cancel: (id: string) => request(`/api/reviews/${encodeURIComponent(id)}/cancel`, okSchema, undefined, {}),
};
export async function* reviewStream(id: string, signal: AbortSignal) {
  const response = await fetch(`/api/reviews/${encodeURIComponent(id)}/events`, { signal });
  if (!response.ok) { const body = await response.json(); throw new ApiFailure(body.error?.code ?? "bad_response", body.error?.message ?? "Review failed"); }
  for await (const item of readSse(response)) {
    const data: unknown = JSON.parse(item.data);
    if (item.event === "progress") yield { event: "progress" as const, data: reviewProgressSchema.parse(data) };
    if (item.event === "move") yield { event: "move" as const, data: reviewPlySchema.parse(data) };
    if (item.event === "done") { yield { event: "done" as const, data: reviewSchema.parse(data) }; return; }
    if (item.event === "error") { const body = data as { error?: { message?: string } }; throw new ApiFailure("review_failed", body.error?.message ?? "Review failed"); }
  }
  throw new ApiFailure("bad_response", "Review stream ended before completion");
}
export const reviewStreams = { events: reviewStream };
