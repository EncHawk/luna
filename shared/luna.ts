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
  // Empty: Luna's insight. Otherwise Luna's insight first, then alternating turns ending with the player's question.
  history: z.array(lunaTurnSchema).max(24).default([])
    .refine(h => !h.length || (h[0]!.role === "assistant" && h.at(-1)!.role === "user" && h.every((t, i) => t.role === (i % 2 ? "user" : "assistant"))), "History must start with Luna's insight and alternate, ending with a question"),
}).strict();
export type LunaTurn = z.infer<typeof lunaTurnSchema>;
export type LunaRequest = z.input<typeof lunaRequestSchema>;
export interface LunaCheck { ok: boolean; reasons: string[] }
export type LunaEvent =
  | { event: "status"; data: { state: string; message?: string } }
  | { event: "brief"; data: { assessment: string; best: string; human: boolean; rating: number; depth: number } }
  /** The question named moves: Luna answers about the position they reach. `skipped` moves were not legal on the way. */
  | { event: "focus"; data: { label: string; fen: string; skipped: string[] } }
  | { event: "retry"; data: { attempt: number; reasons: string[] } }
  | { event: "token"; data: { text: string } }
  | { event: "done"; data: { kind: "insight" | "reply"; text: string; moveRefs: MoveRef[]; check: LunaCheck; model: string } };
