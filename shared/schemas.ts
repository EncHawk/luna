import { z } from "zod";
import { MAIA_RATINGS } from "./constants";

export const availableMemorySchema = z.object({ availableBytes: z.number().int().nonnegative().nullable(), method: z.enum(["vm_stat", "os.freemem", "unavailable"]) }).strict();

export const healthSchema = z.object({
  ok: z.boolean(),
  engine: z.object({
    name: z.string().nullable(), version: z.string().nullable(),
    poolSize: z.number().int().nonnegative(), busy: z.number().int().nonnegative(),
    state: z.enum(["starting", "idle", "searching", "stopping", "dead"]),
    error: z.string().optional(),
  }),
  narrator: z.object({
    mode: z.enum(["model", "hybrid", "template"]), modelFile: z.string(), memory: availableMemorySchema.optional(),
    state: z.enum(["not_implemented", "idle", "loading_model", "ready", "template"]), error: z.string().optional(),
  }),
  luna: z.object({ available: z.boolean(), model: z.string() }).optional(),
  maia: z.object({ available: z.boolean(), ratings: z.array(z.number().int()), error: z.string().optional() }),
  db: z.object({ ok: z.boolean() }),
});

export const colorSchema = z.enum(["w", "b"]);
export const pieceTypeSchema = z.enum(["p", "n", "b", "r", "q", "k"]);
export const squareSchema = z.templateLiteral([z.enum(["a", "b", "c", "d", "e", "f", "g", "h"]), z.union([z.literal(1), z.literal(2), z.literal(3), z.literal(4), z.literal(5), z.literal(6), z.literal(7), z.literal(8)])]);
export const uciMoveSchema = z.string().regex(/^[a-h][1-8][a-h][1-8][qrbn]?$/);
export const moveRefSchema = z.object({
  id: z.string(), san: z.string(), start: z.number().int().nonnegative(), end: z.number().int().positive(),
  fenBefore: z.string(), line: z.array(uciMoveSchema).min(1), lineSan: z.array(z.string()).min(1),
  role: z.enum(["played", "refutation", "better", "threat"]),
}).strict().refine(ref => ref.end - ref.start === ref.san.length && ref.line.length === ref.lineSan.length && ref.lineSan[0] === ref.san, "Move reference must match its text and line");
export const moveSchema = z.object({
  uci: uciMoveSchema, san: z.string(), from: squareSchema, to: squareSchema,
  promotion: pieceTypeSchema.optional(), captured: pieceTypeSchema.optional(),
  flags: z.array(z.enum(["capture", "check", "mate", "castle", "enPassant", "promotion"])),
});
export const positionRequestSchema = z.object({ fen: z.string(), moves: z.array(uciMoveSchema).optional() }).strict();
export const fenImportRequestSchema = z.object({ input: z.string() }).strict();
export const historyEntrySchema = z.object({ uci: uciMoveSchema, san: z.string(), fen: z.string() });
/** One move in the analysis tree. `id` is the uci path from the root joined by "." (deterministic); children[0] is the main continuation. */
export const moveNodeSchema = z.object({
  id: z.string(), uci: uciMoveSchema, san: z.string(), fen: z.string(),
  prepStatus: z.enum(["theory", "engine", "practice", "repertoire", "transposition"]).optional(),
  shapes: z.array(z.object({ from: squareSchema, to: squareSchema, brush: z.enum(["green", "red", "blue", "yellow"]) })).max(64).optional(),
  comment: z.string().max(4000).optional(), nags: z.array(z.number().int().min(1).max(255)).max(8).optional(),
  get children(): z.ZodArray<typeof moveNodeSchema> { return z.array(moveNodeSchema); },
});
export const pgnTreeRequestSchema = z.object({ pgn: z.string().min(1) }).strict();
export const pgnTreeSchema = z.object({ initialFen: z.string(), headers: z.record(z.string(), z.string()), children: z.array(moveNodeSchema), warnings: z.array(z.string()) });
export const openingRequestSchema = z.object({ fens: z.array(z.string()).max(600) }).strict();
export const openingSchema = z.object({ opening: z.object({ eco: z.string(), name: z.string(), ply: z.number().int().nonnegative() }).nullable(), available: z.boolean() });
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
const squaresSchema = z.array(squareSchema);
const factBase = z.object({ id: z.string(), side: colorSchema, squares: squaresSchema, pieces: z.array(z.string()), salience: z.number().min(0).max(100), text: z.string() });
export const factSchema = z.discriminatedUnion("type", [
  factBase.extend({ type: z.literal("hanging"), data: z.object({ square: squareSchema, piece: pieceTypeSchema, attackers: squaresSchema, defenders: squaresSchema, seeGain: z.number() }) }),
  factBase.extend({ type: z.literal("pin"), data: z.object({ pinner: squareSchema, pinned: squareSchema, target: squareSchema, absolute: z.boolean() }) }),
  factBase.extend({ type: z.literal("fork"), data: z.object({ move: moveSchema, forker: squareSchema, targets: squaresSchema }) }),
  factBase.extend({ type: z.literal("skewer"), data: z.object({ attacker: squareSchema, front: squareSchema, back: squareSchema }) }),
  factBase.extend({ type: z.literal("discovered"), data: z.object({ move: moveSchema, mover: squareSchema, slider: squareSchema, target: squareSchema, isCheck: z.boolean() }) }),
  factBase.extend({ type: z.literal("trapped"), data: z.object({ square: squareSchema, piece: pieceTypeSchema, escapes: squaresSchema }) }),
  factBase.extend({ type: z.literal("mate_threat"), data: z.object({ move: moveSchema, mateIn: z.literal(1), source: z.enum(["legal", "before", "after"]) }) }),
  factBase.extend({ type: z.literal("only_move"), data: z.object({ best: moveSchema, secondBest: moveSchema, gap: z.number() }) }),
  factBase.extend({ type: z.literal("material"), data: z.object({ balance: z.number(), imbalance: z.array(z.string()) }) }),
  factBase.extend({ type: z.literal("king_safety"), data: z.object({ king: squareSchema, shield: squaresSchema, openFiles: z.array(z.object({ file: z.string(), kind: z.enum(["open", "half_open"]) })), attackers: squaresSchema, castled: z.boolean() }) }),
  factBase.extend({ type: z.literal("pawn_structure"), data: z.object({ type: z.enum(["isolated", "doubled", "passed", "protected_passed", "islands"]), squares: squaresSchema, count: z.number().int().optional() }) }),
  factBase.extend({ type: z.literal("activity"), data: z.object({ piece: pieceTypeSchema, square: squareSchema, kind: z.enum(["open_file", "semi_open_file", "seventh_rank", "outpost"]) }) }),
  factBase.extend({ type: z.literal("development"), data: z.object({ undeveloped: squaresSchema, centre: squaresSchema }) }),
  factBase.extend({ type: z.literal("passed_race"), data: z.object({ pawn: squareSchema, distance: z.number().int(), kingDistances: z.object({ w: z.number().int(), b: z.number().int() }) }) }),
]);
export const classificationSchema = z.enum(["best", "good", "inaccuracy", "mistake", "blunder", "only_move"]);
export const probeResultSchema = z.object({
  kind: z.enum(["before", "after"]), skipped: z.enum(["in_check", "move_gives_check", "illegal_flip", "no_move", "not_requested", "terminal"]).optional(),
  fen: z.string().optional(), threatMove: moveSchema.optional(), pvUci: z.array(uciMoveSchema).optional(), pvSan: z.array(z.string()).optional(),
  swingPct: z.number().optional(), real: z.boolean(),
});
export const probesSchema = z.object({ threatBefore: probeResultSchema, threatAfter: probeResultSchema });
export const moveFactsSchema = z.object({
  flags: moveSchema.shape.flags, captured: pieceTypeSchema.optional(), seeAtDestination: z.number(), leavesHanging: squaresSchema, defends: squaresSchema,
  discoversAttack: z.array(factSchema), parriesThreat: z.boolean(), createsThreat: probeResultSchema.nullable(),
  refutation: z.object({ move: moveSchema, pvSan: z.array(z.string()), pvUci: z.array(uciMoveSchema) }).nullable(), materialAlongPv: z.array(z.number()),
});
export const maiaRatingSchema = z.union(MAIA_RATINGS.map(rating => z.literal(rating)));
export const humanLikeRequestSchema = z.object({ fen: z.string(), rating: maiaRatingSchema }).strict();
export const humanLikeSchema = z.object({ rating: maiaRatingSchema, engineBest: moveSchema.optional(), depth: z.number().int().nonnegative().optional(), moves: z.array(z.object({ uci: uciMoveSchema, san: z.string(), prob: z.number().min(0).max(100) })).max(5), flags: z.array(z.enum(["hard_to_find", "popular_mistake"])) }).refine(value => value.moves.reduce((sum, move) => sum + move.prob, 0) <= 100, "Top-five probabilities must sum to at most 100");
export const evidencePacketSchema = z.object({
  position: z.object({ fen: z.string(), turn: colorSchema, moveNumber: z.number().int(), phase: z.enum(["opening", "middlegame", "endgame"]), pieces: z.object({ w: z.array(z.string()), b: z.array(z.string()) }) }),
  eval: scoreSchema.nullable(),
  lines: z.array(z.object({ rank: z.number().int(), move: moveSchema, score: scoreSchema, pvSan: z.array(z.string()).max(12), pvUci: z.array(uciMoveSchema).max(12), materialAlongPv: z.array(z.number()).max(12) })).max(5),
  playedMove: z.object({ move: moveSchema, rank: z.union([z.number().int(), z.string()]), winBefore: z.number(), winAfter: z.number(), loss: z.number(), classification: classificationSchema, refutationPv: z.array(z.string()), facts: moveFactsSchema }).optional(),
  facts: z.object({ w: z.array(factSchema).max(12), b: z.array(factSchema).max(12) }), threats: probesSchema,
  humanlike: humanLikeSchema.optional(),
  lastMove: z.object({ fenBefore: z.string(), move: moveSchema }).optional(),
  meta: z.object({ evidenceVersion: z.literal("evidence.v1"), engine: z.string(), depth: z.number().int(), multipv: z.number().int(), generatedAt: z.null() }),
});
export const evidenceRequestSchema = z.object({ fen: z.string(), lastMove: z.object({ fenBefore: z.string(), uci: uciMoveSchema }).strict().optional(), move: uciMoveSchema.optional(), depth: z.number().int().min(1).max(30).optional(), multipv: z.number().int().min(1).max(5).optional() }).strict();
export const analysisResultSchema = z.object({
  fen: z.string(), depth: z.number().int().nonnegative(), multipv: z.number().int().min(1).max(5), engine: z.string(),
  terminal: z.enum(["checkmate", "stalemate"]).nullable(), winner: colorSchema.nullable(),
  score: scoreSchema.nullable(), lines: z.array(lineSchema), evidence: evidencePacketSchema.nullable(),
});
export const analysisProgressSchema = z.object({
  depth: z.number().int().nonnegative(), lines: z.array(lineSchema), nps: z.number().nonnegative(), elapsedMs: z.number().nonnegative(),
});
export const analyzeRequestSchema = z.object({
  fen: z.string(), depth: z.number().int().min(1).max(30).optional(), multipv: z.number().int().min(1).max(5).optional(),
  movetime: z.number().int().positive().max(30000).optional(), fresh: z.boolean().optional(),
  facts: z.boolean().optional(), probes: z.boolean().optional(),
}).strict();


// M5 import and review contracts.
export const pgnImportRequestSchema = z.object({ pgn: z.string().min(1), side: colorSchema.optional() }).strict();
export const usernameSchema = z.string().regex(/^[a-zA-Z0-9_-]{1,64}$/);
export const lichessImportRequestSchema = z.object({ username: usernameSchema.optional(), game: z.string().optional(), max: z.number().int().min(1).max(50).optional(), since: z.number().int().nonnegative().safe().optional(), side: colorSchema.optional() }).strict().refine(v => Boolean(v.username) !== Boolean(v.game), "Supply username or game");
export const chesscomImportRequestSchema = z.object({ username: usernameSchema, year: z.number().int().min(2000).max(9999), month: z.number().int().min(1).max(12), side: colorSchema.optional() }).strict();
export const gamePlySchema = z.object({ ply: z.number().int().positive(), uci: uciMoveSchema, san: z.string(), fenBefore: z.string(), fenAfter: z.string() });
export const gameSummarySchema = z.object({ id: z.string(), source: z.enum(["pgn", "lichess", "chesscom"]), white: z.string(), black: z.string(), result: z.string(), whiteElo: z.number().int().optional(), blackElo: z.number().int().optional(), playedAt: z.string().optional(), plyCount: z.number().int().nonnegative(), side: colorSchema.optional(), warnings: z.array(z.string()) });
export const gameSchema = gameSummarySchema.extend({ headers: z.record(z.string(), z.string()), initialFen: z.string(), plies: z.array(gamePlySchema) });
export const reviewRequestSchema = z.object({ gameId: z.string().min(1).optional(), pgn: z.string().min(1).optional(), depth: z.number().int().min(10).max(24).default(16), multipv: z.number().int().min(1).max(5).default(3), side: colorSchema.optional() }).strict().refine(v => Boolean(v.gameId) !== Boolean(v.pgn), "Supply gameId or pgn");
export const reviewPlySchema = gamePlySchema.extend({ color: colorSchema, move: moveSchema, winBefore: z.number().min(0).max(100), winAfter: z.number().min(0).max(100), loss: z.number().min(0).max(100), accuracy: z.number().min(0).max(100), classification: classificationSchema, flags: z.array(z.literal("missed_mate")), bestMove: moveSchema, tags: z.array(z.string()), analysis: analysisResultSchema, afterAnalysis: analysisResultSchema });
export const reviewProgressSchema = z.object({ done: z.number().int().nonnegative(), total: z.number().int().nonnegative() });
export const reviewSchema = z.object({ id: z.string(), gameId: z.string(), status: z.enum(["queued", "running", "done", "failed", "cancelled"]), depth: z.number().int(), multipv: z.number().int(), side: colorSchema.optional(), progress: reviewProgressSchema, accuracy: z.object({ white: z.number().nullable(), black: z.number().nullable() }), counts: z.record(classificationSchema, z.number().int().nonnegative()), error: z.string().nullable(), plies: z.array(reviewPlySchema) });
export const reviewStartedSchema = z.object({ reviewId: z.string() });
export const okSchema = z.object({ ok: z.literal(true) });

// M8: public cards deliberately contain no answer or original played move.
export const themeTagSchema = z.enum(["ignored_threat", "hung_piece", "missed_tactic", "missed_mate", "allowed_tactic", "king_exposed", "endgame_technique", "positional"]);
export const cardSchema = z.object({
  id: z.string(), fen: z.string(), tags: z.array(themeTagSchema), phase: evidencePacketSchema.shape.position.shape.phase,
  gameId: z.string().optional(), ply: z.number().int().positive().optional(), dueAt: z.number().int().nonnegative(),
  state: z.enum(["new", "learning", "review"]),
}).strict();
export const deckFromReviewSchema = z.object({ reviewId: z.string().min(1), side: colorSchema.optional() }).strict();
export const deckCreatedSchema = z.object({ created: z.number().int().nonnegative(), skipped: z.number().int().nonnegative() });
export const deckDueQuerySchema = z.object({ limit: z.coerce.number().int().min(1).max(100).default(20) }).strict();
export const cardGradeSchema = z.object({ move: uciMoveSchema, ms: z.number().int().nonnegative().safe(), hintsUsed: z.number().int().min(0).max(3) }).strict();
export const cardScheduleSchema = z.object({ dueAt: z.number().int().nonnegative(), intervalDays: z.number().int().nonnegative(), ease: z.number().min(1.3), reps: z.number().int().nonnegative(), lapses: z.number().int().nonnegative(), lastQuality: z.number().int().min(0).max(5).nullable() });
export const cardGradeResultSchema = z.object({ correct: z.boolean(), answer: z.object({ bestMove: moveSchema, accepted: z.array(moveSchema), playedMove: moveSchema }), schedule: cardScheduleSchema });
export const deckStatsSchema = z.object({ total: z.number().int().nonnegative(), due: z.number().int().nonnegative(), newRemaining: z.number().int().min(0).max(20), byTag: z.record(themeTagSchema, z.number().int().nonnegative()), byPhase: z.record(evidencePacketSchema.shape.position.shape.phase, z.number().int().nonnegative()), recurringPattern: themeTagSchema.nullable() });

export const explainRequestSchema = evidenceRequestSchema.extend({
  type: z.enum(["why_best", "why_mistake", "why_good", "threat", "compare", "human_vs_engine", "follow_up"]),
  level: z.enum(["beginner", "intermediate", "advanced"]),
  moves: z.tuple([uciMoveSchema, uciMoveSchema]).optional(), question: z.string().max(300).optional(),
  rating: maiaRatingSchema.optional(),
}).strict().superRefine((v, ctx) => {
  if (v.type === "compare" && !v.moves) ctx.addIssue({ code: "custom", path: ["moves"], message: "compare requires two moves" });
  if (v.moves && v.moves[0] === v.moves[1]) ctx.addIssue({ code: "custom", path: ["moves"], message: "comparison moves must differ" });
  if ((v.type === "why_mistake" || v.type === "why_good") && !v.move) ctx.addIssue({ code: "custom", path: ["move"], message: "played-move explanation requires move" });
});

export const reviewExplainRequestSchema = z.object({ ply: z.number().int().positive(), level: z.enum(["beginner", "intermediate", "advanced"]) }).strict();

// M6: pre-reveal contracts deliberately exclude engine answers and full move claims.
export const socraticStartSchema = z.discriminatedUnion("source", [
  z.object({ source: z.literal("board"), fen: z.string() }).strict(),
  z.object({ source: z.literal("review"), reviewId: z.string().min(1), ply: z.number().int().positive().optional() }).strict(),
  z.object({ source: z.literal("card"), cardId: z.string().min(1).optional() }).strict(),
]);
export const socraticHandleSchema = z.object({ handleId: z.uuid() }).strict();
export const socraticHintRequestSchema = socraticHandleSchema.extend({ explanationLevel: reviewExplainRequestSchema.shape.level.optional() }).strict();
export const socraticRoundSchema = z.object({ handleId: z.uuid(), position: positionViewSchema, hintsUsed: z.literal(0), scoreCap: z.literal(100) }).strict();
export const hintClaimSchema = z.discriminatedUnion("type", [
  z.object({ type: z.literal("theme"), theme: z.enum(["check", "fork", "hanging", "mate_threat"]), status: z.literal("verified") }).strict(),
  z.object({ type: z.literal("origin"), square: squareSchema, status: z.literal("verified") }).strict(),
  z.object({ type: z.literal("destination_file"), file: z.enum(["a", "b", "c", "d", "e", "f", "g", "h"]), status: z.literal("verified") }).strict(),
  z.object({ type: z.literal("principle"), status: z.literal("principle") }).strict(),
]);
export const socraticHintSchema = z.object({ level: z.number().int().min(1).max(3), text: z.string(), highlight: z.array(squareSchema).max(1), scoreCap: z.number().int().min(0).max(100), claims: z.array(hintClaimSchema).length(1) }).strict();
export const socraticGuessSchema = socraticHandleSchema.extend({ move: uciMoveSchema }).strict();
export const guessResultSchema = z.object({ rank: z.number().int().min(1).max(5).nullable(), loss: z.number().min(0).max(100), classification: classificationSchema,
  accuracy: z.number().min(0).max(100), score: z.number().int().min(0).max(100), hintsUsed: z.number().int().min(0).max(3), scoreCap: z.number().int().min(0).max(100),
  accepted: z.boolean(), move: moveSchema, bestMove: moveSchema, lines: z.array(lineSchema).max(5), explainRequest: explainRequestSchema,
}).strict();
export const socraticExplainSchema = socraticHandleSchema.extend({ level: reviewExplainRequestSchema.shape.level }).strict();

/** Board display preferences: one additive settings key, so older databases simply fill the defaults. */
export const boardPrefsSchema = z.object({
  theme: z.enum(["violet", "midnight", "dusk", "coral", "mint", "ice", "sand", "mono", "green", "wood", "blue", "slate"]).default("violet"),
  pieceSize: z.enum(["small", "medium", "large"]).default("large"),
  coordinates: z.enum(["inside", "outside", "off"]).default("inside"),
  animation: z.boolean().default(true),
  sounds: z.boolean().default(true),
  soundSet: z.enum(["wood", "felt", "glass", "arcade"]).default("wood"),
  bestMoveArrow: z.boolean().default(true),
}).strict();
export const settingsSchema = z.object({
  defaultLevel: z.enum(["beginner", "intermediate", "advanced"]).default("intermediate"),
  depth: z.number().int().min(8).max(30).default(18), multipv: z.number().int().min(1).max(5).default(3),
  prepDepth: z.number().int().min(8).max(30).default(30),
  prepMovetime: z.number().int().min(0).max(30000).default(0),
  reviewDepth: z.number().int().min(10).max(24).default(16),
  narratorMode: z.enum(["model", "hybrid", "template"]).default("template"),
  narratorProvider: z.enum(["auto", "ollama", "llama"]).default("auto"),
  narratorModelFile: z.string().regex(/^[A-Za-z0-9][A-Za-z0-9._-]*\.gguf$/i).nullable().default(null),
  humanRating: z.number().int().min(1100).max(1900).refine(n => (n - 1100) % 200 === 0, "Choose 1100, 1300, 1500, 1700 or 1900").default(1500),
  showThreats: z.boolean().default(false), orientation: z.preprocess(v => v === "auto" ? "w" : v, z.enum(["w", "b"])).default("w"),
  theme: z.enum(["system", "light", "dark"]).default("system"),
  board: boardPrefsSchema.prefault({}),
}).strict();
export const settingsUpdateSchema = z.object({
  defaultLevel: settingsSchema.shape.defaultLevel.removeDefault().optional(), depth: settingsSchema.shape.depth.removeDefault().optional(),
  prepDepth: settingsSchema.shape.prepDepth.removeDefault().optional(), prepMovetime: settingsSchema.shape.prepMovetime.removeDefault().optional(),
  multipv: settingsSchema.shape.multipv.removeDefault().optional(), reviewDepth: settingsSchema.shape.reviewDepth.removeDefault().optional(),
  narratorProvider: settingsSchema.shape.narratorProvider.removeDefault().optional(),
  narratorMode: settingsSchema.shape.narratorMode.removeDefault().optional(), narratorModelFile: settingsSchema.shape.narratorModelFile.removeDefault().optional(),
  humanRating: settingsSchema.shape.humanRating.removeDefault().optional(), showThreats: settingsSchema.shape.showThreats.removeDefault().optional(),
  orientation: settingsSchema.shape.orientation.removeDefault().optional(), theme: settingsSchema.shape.theme.removeDefault().optional(),
  board: boardPrefsSchema.optional(),
}).strict();
export const modelChoiceSchema = z.object({ file: z.string(), name: z.string(), sizeBytes: z.number().positive(), installed: z.boolean(), minLlamaCpp: z.string(), license: z.string() });
