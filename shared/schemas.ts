import { z } from "zod";

export const healthSchema = z.object({
  ok: z.boolean(),
  engine: z.object({
    name: z.string().nullable(), version: z.string().nullable(),
    poolSize: z.number().int().nonnegative(), busy: z.number().int().nonnegative(),
    state: z.enum(["starting", "idle", "searching", "stopping", "dead"]),
    error: z.string().optional(),
  }),
  narrator: z.object({
    mode: z.enum(["model", "hybrid", "template"]), modelFile: z.string(),
    state: z.literal("not_implemented"),
  }),
  maia: z.object({ available: z.boolean(), ratings: z.array(z.number().int()) }),
  db: z.object({ ok: z.boolean() }),
});

export const colorSchema = z.enum(["w", "b"]);
export const pieceTypeSchema = z.enum(["p", "n", "b", "r", "q", "k"]);
export const squareSchema = z.templateLiteral([z.enum(["a", "b", "c", "d", "e", "f", "g", "h"]), z.union([z.literal(1), z.literal(2), z.literal(3), z.literal(4), z.literal(5), z.literal(6), z.literal(7), z.literal(8)])]);
export const uciMoveSchema = z.string().regex(/^[a-h][1-8][a-h][1-8][qrbn]?$/);
export const moveSchema = z.object({
  uci: uciMoveSchema, san: z.string(), from: squareSchema, to: squareSchema,
  promotion: pieceTypeSchema.optional(), captured: pieceTypeSchema.optional(),
  flags: z.array(z.enum(["capture", "check", "mate", "castle", "enPassant", "promotion"])),
});
export const positionRequestSchema = z.object({ fen: z.string(), moves: z.array(uciMoveSchema).optional() }).strict();
export const fenImportRequestSchema = z.object({ input: z.string() }).strict();
export const historyEntrySchema = z.object({ uci: uciMoveSchema, san: z.string(), fen: z.string() });
export const positionViewSchema = z.object({
  fen: z.string(), turn: colorSchema, moveNumber: z.number().int().positive(),
  board: z.array(z.string().regex(/^[pnbrqkPNBRQK.]{8}$/)).length(8),
  pieces: z.array(z.object({ sq: squareSchema, type: pieceTypeSchema, color: colorSchema })),
  legalMoves: z.array(moveSchema),
  status: z.object({ check: z.boolean(), checkmate: z.boolean(), stalemate: z.boolean(), insufficientMaterial: z.boolean(), fiftyMove: z.boolean() }),
  material: z.object({ white: z.number(), black: z.number(), balance: z.number() }),
  lastMove: z.object({ uci: uciMoveSchema, san: z.string() }).optional(), history: z.array(historyEntrySchema).optional(),
});
export const fenImportResultSchema = positionViewSchema.extend({ warnings: z.array(z.object({ code: z.string(), message: z.string() })) });

export const scoreSchema = z.object({
  cp: z.number().int().nullable(), mate: z.number().int().nullable(),
  winPct: z.number().min(0).max(100),
  wdl: z.tuple([z.number().int().nonnegative(), z.number().int().nonnegative(), z.number().int().nonnegative()]).refine(wdl => wdl.reduce((sum, n) => sum + n, 0) === 1000, "WDL must sum to 1000").optional(),
}).refine(score => (score.cp === null) !== (score.mate === null), "Score needs exactly one of cp or mate");
export const lineSchema = z.object({
  rank: z.number().int().positive(), move: moveSchema, score: scoreSchema,
  depth: z.number().int().nonnegative(), pvUci: z.array(uciMoveSchema).min(1), pvSan: z.array(z.string()).min(1),
});
export const analysisResultSchema = z.object({
  fen: z.string(), depth: z.number().int().nonnegative(), multipv: z.number().int().min(1).max(5), engine: z.string(),
  terminal: z.enum(["checkmate", "stalemate"]).nullable(), winner: colorSchema.nullable(),
  score: scoreSchema.nullable(), lines: z.array(lineSchema), evidence: z.null(),
});
export const analysisProgressSchema = z.object({
  depth: z.number().int().nonnegative(), lines: z.array(lineSchema), nps: z.number().nonnegative(), elapsedMs: z.number().nonnegative(),
});
export const analyzeRequestSchema = z.object({
  fen: z.string(), depth: z.number().int().min(1).max(30).optional(), multipv: z.number().int().min(1).max(5).optional(),
  movetime: z.number().int().positive().max(30000).optional(), fresh: z.boolean().optional(),
  facts: z.literal(false).optional(), probes: z.literal(false).optional(),
}).strict();
