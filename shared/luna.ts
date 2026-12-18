import { z } from "zod";
import { uciMoveSchema } from "./schemas";
import type { MoveRef } from "./types";

/** Talking to Luna, the fine-tuned Insights model, about one position. */
export const lunaTurnSchema = z.object({ role: z.enum(["user", "assistant"]), content: z.string().trim().min(1).max(2000) }).strict();
export const lunaRequestSchema = z.object({
  fen: z.string().min(1).max(120),
  lastMove: z.object({ fenBefore: z.string().min(1).max(120), uci: uciMoveSchema }).strict().optional(),
  rating: z.number().int().min(1100).max(1900).refine(n => (n - 1100) % 200 === 0, "Choose 1100, 1300, 1500, 1700 or 1900").optional(),
  depth: z.number().int().min(1).max(30).optional(),
  // Empty: Luna's insight. Otherwise alternating turns ending with the player's question; a first question with no
  // insight before it is answered with the insight itself.
  history: z.array(lunaTurnSchema).max(24).default([])
    .refine(h => !h.length || (h.at(-1)!.role === "user" && h.every((t, i) => i === 0 || t.role !== h[i - 1]!.role)), "History must alternate and end with a question"),
}).strict();
export type LunaTurn = z.infer<typeof lunaTurnSchema>;
export type LunaRequest = z.input<typeof lunaRequestSchema>;
export interface LunaCheck { ok: boolean; reasons: string[] }
export type LunaEvent =
  | { event: "status"; data: { state: string; message?: string } }
  | { event: "brief"; data: { assessment: string; best: string; human: boolean; rating: number; depth: number } }
  /** Luna asked the engine about a line (label: the moves played, numbered); a move that could not be played says why. */
  | { event: "tool"; data: { label: string; notLegal?: { move: string; reason: string } } }
  | { event: "retry"; data: { attempt: number; reasons: string[] } }
  | { event: "token"; data: { text: string } }
  | { event: "done"; data: { kind: "insight" | "reply"; text: string; moveRefs: MoveRef[]; check: LunaCheck; model: string; repeat?: boolean } };
