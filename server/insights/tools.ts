import type { ChatMessage } from "../narrator/client";
import { Position } from "../chess/position";
import { assessment, renderInsightPrompt, type InsightFeatures, type InsightLine, type InsightScore, type Side } from "./features";
import { pairedLine, PAIRED_LINE_RULE } from "./lines";
import { prompt } from "./prompts";

/** The engine as a tool: Luna names moves, the app plays them and asks Stockfish. */
export const ANALYSE_TOOL = { type: "function", function: { name: "analyse", description: prompt("analyse-tool"), parameters: { type: "object", properties: { moves: { type: "array", items: { type: "string" }, description: "SAN moves to play first, in order, e.g. [\"Bc4\", \"Nf6\"]" } }, required: ["moves"] } } };

/** Luna's chat system prompt (prompts/coach-chat): the conversation rules plus the trained brief as notes. */
export function renderChatPrompt(f: InsightFeatures): ChatMessage {
  return { role: "system", content: prompt("coach-chat", { paired_lines: PAIRED_LINE_RULE, brief: renderInsightPrompt(f)[1]!.content }) };
}

const sideName = (s: Side) => s === "w" ? "White" : "Black";
const PIECE: Record<string, string> = { K: "king", Q: "queen", R: "rook", B: "bishop", N: "knight" };
const norm = (san: string) => san.trim().replace(/[+#!?]+$/, "").replace(/0/g, "O");

/** A SAN the player or Luna wrote, matched leniently: a missing or extra "x" or check sign still counts. */
export function findMove(p: Position, san: string) {
  const want = norm(san), legal = p.legalMoves();
  const exact = legal.find(m => norm(m.san) === want);
  if (exact) return exact;
  const loose = (s: string) => norm(s).replace(/x/g, "");
  const matches = legal.filter(m => loose(m.san) === loose(want));
  return matches.length === 1 ? matches[0] : undefined;
}

/** Why a move cannot be played, in words a coach can repeat. Computed from the board, never guessed. */
export function illegalReason(p: Position, san: string): string {
  const turn = p.fen().split(" ")[1] as Side, other: Side = turn === "w" ? "b" : "w", want = norm(san);
  if (/^O-O(-O)?$/.test(want)) return `${sideName(turn)} cannot castle that way here.`;
  const to = /([a-h][1-8])(?:=[QRBN])?$/.exec(want)?.[1];
  const letter = /^[KQRBN]/.exec(want)?.[0], piece = letter ? PIECE[letter]! : "pawn";
  if (!to) return `${san} is not a move.`;
  let theirs = false;
  try { theirs = !!findMove(Position.fromStrictFen(p.fen().replace(/ [wb] /, ` ${other} `).replace(/ [a-h][36] /, " - ")), san); }
  catch { /* With the other side to move the position may be illegal (a king in check): no hint then. */ }
  if (theirs) return `It is ${sideName(turn)}'s move, and ${san} is a ${sideName(other)} move.`;
  return `${sideName(turn)} has no ${piece} that can move to ${to} in this position.`;
}

export interface AnalysedLine { line: string; assessment: string }
export interface AnalyseResult {
  /** The moves that were played from the current position, paired. */
  played: string;
  /** Present when a requested move could not be played: everything after it was ignored. */
  notLegal?: { move: string; reason: string };
  sideToMove: string;
  assessment: string;
  lines: AnalysedLine[];
  notes?: string[];
}
/** What a tool call reached: the moves played from the root, and the position's own features. */
export interface ToolReach { played: { san: string; uci: string }[]; features: InsightFeatures }

/** Plays the requested moves from the root while they are legal; the rest is reported, never guessed. */
export function playRequest(rootFen: string, moves: unknown): { played: { san: string; uci: string; fenBefore: string }[]; fen: string; notLegal?: { move: string; reason: string } } {
  const asked = Array.isArray(moves) ? moves.map(m => String(m)).filter(m => m.trim()) : [];
  let p = Position.fromStrictFen(rootFen);
  const played: { san: string; uci: string; fenBefore: string }[] = [];
  for (const san of asked) {
    const move = findMove(p, san);
    if (!move) return { played, fen: p.fen(), notLegal: { move: san, reason: illegalReason(p, san) } };
    played.push({ san: move.san, uci: move.uci, fenBefore: p.fen() });
    p = p.play(move.uci);
  }
  return { played, fen: p.fen() };
}

/** The tool's answer, in the paired format Luna reads best. Shared by the app and the benchmark. */
export function analysisResult(rootTurn: Side, played: string[], reached: { turn: Side; eval: InsightScore; lines: Pick<InsightLine, "pvSan" | "cp" | "mate" | "winPct">[]; notes?: string[] }, notLegal?: { move: string; reason: string }): AnalyseResult {
  return {
    played: played.length ? pairedLine(played, rootTurn) : "(nothing: still the current position)",
    ...(notLegal ? { notLegal } : {}),
    sideToMove: sideName(reached.turn),
    assessment: assessment(reached.eval),
    lines: reached.lines.map(l => ({ line: pairedLine(l.pvSan, reached.turn), assessment: assessment(l) })),
    ...(reached.notes?.length ? { notes: reached.notes } : {}),
  };
}

/**
 * Lines the checker and the hover boards may use after tool calls: each reached position's lines
 * from that position, and the played moves joined to its best line from the root.
 */
export function reachedLines(rootFen: string, reaches: ToolReach[]): InsightLine[] {
  return reaches.flatMap(({ played, features: f }) => {
    const own = f.lines.map(l => ({ ...l, fen: f.fen }));
    const best = f.lines[0];
    const joined = played.length && best ? [{ ...best, fen: rootFen, san: played[0]!.san, uci: played[0]!.uci, pvSan: [...played.map(m => m.san), ...best.pvSan], pvUci: [...played.map(m => m.uci), ...best.pvUci] }] : [];
    return [...joined, ...own];
  });
}
