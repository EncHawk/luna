import { z } from "zod";
import { cardSchema, cardGradeResultSchema, deckCreatedSchema, deckStatsSchema } from "../../shared/schemas";
import type { CardGrade, Color } from "../../shared/types";
import { request } from "./client";
export const deckApi = {
  fromReview: (reviewId: string, side?: Color) => request("/api/deck/from-review", deckCreatedSchema, undefined, { reviewId, ...(side ? { side } : {}) }),
  due: (signal?: AbortSignal) => request("/api/deck/due", z.array(cardSchema), signal),
  stats: (signal?: AbortSignal) => request("/api/deck/stats", deckStatsSchema, signal),
  grade: (id: string, body: CardGrade, signal?: AbortSignal) => request(`/api/deck/${encodeURIComponent(id)}/grade`, cardGradeResultSchema, signal, body),
};
