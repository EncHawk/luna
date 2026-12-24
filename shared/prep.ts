import { z } from "zod";
import type { AnalysisResult, Classification, Color, MoveNode, MoveRef, Score, Square } from "./types";
import { START_FEN } from "./constants";
import { squareSchema } from "./schemas";
export const shapeSchema = z.object({ from: squareSchema, to: squareSchema, brush: z.enum(["green", "red", "blue", "yellow"]) }).strict();
export type PrepShape = z.infer<typeof shapeSchema>;
const colors = { G: "green", R: "red", B: "blue", Y: "yellow" } as const;
export function pgnShapes(text: string): PrepShape[] {
  const shapes: PrepShape[] = [];
  for (const match of text.matchAll(/\[%c(al|sl)\s+([^\]]+)\]/g)) for (const token of match[2]!.split(",")) {
    const hit = /^([GRBY])([a-h][1-8])([a-h][1-8])?$/.exec(token.trim());
    if (!hit || (match[1] === "al" && !hit[3]) || (match[1] === "sl" && hit[3])) continue;
    const shape = shapeSchema.parse({ from: hit[2], to: hit[3] ?? hit[2], brush: colors[hit[1] as keyof typeof colors] });
    if (!shapes.some(s => JSON.stringify(s) === JSON.stringify(shape))) shapes.push(shape);
  }
  return shapes.slice(0, 64);
}
export function shapesPgn(shapes: readonly PrepShape[] = []) {
  const code = (shape: PrepShape) => Object.entries(colors).find(([, color]) => color === shape.brush)![0];
  return ["al", "sl"].map(kind => {
    const tokens = shapes.filter(s => (s.from === s.to) === (kind === "sl")).map(s => code(s) + s.from + (kind === "al" ? s.to : ""));
    return tokens.length ? `[%c${kind} ${tokens.join(",")}]` : "";
  }).filter(Boolean).join(" ");
}
export interface Study { id: string; title: string; createdAt: number; updatedAt: number }
export interface Chapter { id: string; studyId: string; title: string; revision: number; repertoire: Color | null; initialFen: string; headers: Record<string, string>; children: MoveNode[]; rootComment: string; rootShapes: PrepShape[] }
export const chapterInputSchema = z.object({ studyId: z.string().min(1).max(120), title: z.string().trim().min(1).max(180), revision: z.number().int().nonnegative().optional(), repertoire: z.enum(["w", "b"]).nullable().default(null), initialFen: z.string().max(180).default(START_FEN), headers: z.record(z.string().max(60), z.string().max(4000)).default({}), children: z.array(z.unknown()).max(5000).default([]), rootComment: z.string().max(4000).default(""), rootShapes: z.array(shapeSchema).max(64).default([]) }).strict();
export type ChapterInput = z.infer<typeof chapterInputSchema>;
export const exploreOptionsSchema = z.object({ depth: z.number().int().min(8).max(30).default(18), multipv: z.number().int().min(2).max(5).default(3), movetime: z.number().int().min(0).max(30000).default(500), nodes: z.number().int().min(0).max(100000000).default(0), maxPositions: z.number().int().min(1).max(32).default(8), maxPlies: z.number().int().min(1).max(12).default(4), branching: z.number().int().min(1).max(3).default(2), totalMs: z.number().int().min(200).max(120000).default(8000), prefetch: z.number().int().min(0).max(1).default(0) }).strict();
export type ExploreOptions = z.infer<typeof exploreOptionsSchema>;
export interface PrepInsight { id: string; kind: "critical" | "novelty" | "surprise" | "trap" | "evalSwing" | "structure" | "plan"; fen: string; text: string; squares: Square[]; source: "board" | "engine" | "heuristic"; moveRefs?: MoveRef[] }
export interface ExploredPosition { path: string[]; analysis: AnalysisResult; insights: PrepInsight[]; narration: { title: string; text: string; moveRefs: MoveRef[]; score: Score | null }[] }
export interface Exploration { id: string; chapterId: string; initialFen: string; options: ExploreOptions; frontier: { path: string[]; ply: number; heuristic?: boolean }[]; visited: string[]; results: ExploredPosition[]; status: "running" | "paused" | "complete"; elapsedMs: number }
export interface PrepObservation { id: string; chapterId: string | null; fen: string; move: string; san?: string; source: "practice" | "game"; side?: Color | null; sourceId: string; classification: Classification | null; loss: number | null; flags: ("leftTheory" | "repertoireDeviation" | "engineMistake" | "unpreparedSurprise")[]; book: boolean; repertoire: boolean; createdAt: number; bestMove?: string; accepted?: string[]; depth?: number }
export interface PrepMemory { fen: string; seenCount: number; errorCount: number; lastSeen: number; recentLoss: number | null; previousLoss: number | null; trend: "improving" | "worsening" | "steady" | "unknown"; flags: PrepObservation["flags"]; observation: PrepObservation }
export const prepFen = (fen: string) => fen.split(" ").slice(0, 4).join(" ");

/** UI-free lookup for memory navigation; nodes already carry replay-verified positions. */
export function findChapterPosition(chapter: Pick<Chapter, "initialFen" | "children">, fen: string): string[] | null {
  const key = prepFen(fen); if (prepFen(chapter.initialFen) === key) return [];
  const stack = chapter.children.map(node => ({ node, path: [node.uci] }));
  while (stack.length) { const entry = stack.pop()!; if (prepFen(entry.node.fen) === key) return entry.path; for (const node of entry.node.children) stack.push({ node, path: [...entry.path, node.uci] }); }
  return null;
}
/** A pickable opening card: the family's main line three moves deep for each side. */
export interface OpeningStarter { label: string; side: "w" | "b"; uci: string[]; sans: string[]; board: string[] }

// ---- Explore tab: shared positions (transpositions) and variation outcomes. Pure data, built on the server. ----
/** Everything a page needs to hover-preview a line: start FEN, UCI follow-up, optional caption pieces. */
export interface PreviewSpec { fenBefore: string; line: string[]; maxPlies?: number; label?: string; evalLabel?: string }
export interface UncoveredMove { uci: string; san: string; names: string[] }
export interface SharedPositionHit {
  id: string; fen: string;
  kind: "other-opening" | "other-chapter" | "move-order";
  /** Where Prep Studio had this position in hand. `path` is the chapter path (explored/current/endpoint) or chapter path + engine PV prefix. */
  found: { where: "current" | "endpoint" | "explored" | "engine-line"; label: string; path: string[]; inChapter: boolean };
  route: { uci: string[]; san: string[]; initialFen: string };
  routeOpening: string | null;
  other: { source: "catalog" | "chapter"; eco: string | null; name: string; uci: string[]; san: string[]; initialFen: string; chapterId?: string; studyId?: string; chapterTitle?: string; chapterPath?: string[] };
  /** A user chapter (possibly the current one at another path) that already contains this position. */
  covered: { chapterId: string; studyId: string; chapterTitle: string; path: string[] } | null;
  uncovered: UncoveredMove[];
  preview: PreviewSpec;
}
export interface SharedPositionsResult { hits: SharedPositionHit[]; checked: number; truncated: boolean }
export const sharedPositionsRequestSchema = z.object({
  chapterId: z.string(), path: z.array(z.string().regex(/^[a-h][1-8][a-h][1-8][qrbn]?$/)).max(600).default([]),
  /** Visible engine candidate lines (UCI, from the position at `path`). */
  pvLines: z.array(z.array(z.string().regex(/^[a-h][1-8][a-h][1-8][qrbn]?$/)).max(24)).max(5).default([]),
}).strict();
export const graftTranspositionRequestSchema = z.object({
  chapterId: z.string(), mode: z.enum(["both", "order", "continuations"]).default("both"),
  route: z.array(z.string().regex(/^[a-h][1-8][a-h][1-8][qrbn]?$/)).max(600),
  alt: z.object({ fenBefore: z.string().max(180), uci: z.array(z.string().regex(/^[a-h][1-8][a-h][1-8][qrbn]?$/)).max(600) }).strict().optional(),
  continuations: z.array(z.string().regex(/^[a-h][1-8][a-h][1-8][qrbn]?$/)).max(12).default([]),
}).strict();

export type GamePhase = "opening" | "middlegame" | "endgame";
export interface VariationBranch {
  id: string; source: "study" | "book" | "engine";
  /** The first move and the move it is "instead of" (the study/engine/book main choice at that point). */
  first: { uci: string; san: string }; instead: { uci: string; san: string } | null;
  line: { uci: string[]; san: string[] };
  end: { fen: string; phase: GamePhase; queensOff: boolean; labels: string[]; imbalance: string | null; summary: string };
  score: Score | null; depth: number | null;
  /** Features of the resulting position that no sibling branch from the same divergence point reaches. */
  unique: string[];
  /** Other branches from the same point that end on this exact position (transposition inside the tree). */
  alsoVia: { source: VariationBranch["source"]; san: string }[];
  /** Another catalog opening that names the resulting position, when there is one. */
  namedAs: string | null;
  preview: PreviewSpec;
}
export interface VariationGroup { id: string; path: string[]; fen: string; after: string; branches: VariationBranch[] }
export interface VariationsResult { groups: VariationGroup[]; truncated: boolean }
export const variationsRequestSchema = z.object({ chapterId: z.string(), path: z.array(z.string().regex(/^[a-h][1-8][a-h][1-8][qrbn]?$/)).max(600).default([]) }).strict();
export const graftBranchRequestSchema = z.object({
  chapterId: z.string(), route: z.array(z.string().regex(/^[a-h][1-8][a-h][1-8][qrbn]?$/)).max(600),
  line: z.array(z.string().regex(/^[a-h][1-8][a-h][1-8][qrbn]?$/)).min(1).max(24), source: z.enum(["engine", "book"]),
}).strict();
