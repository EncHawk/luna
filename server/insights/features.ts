import type { ChatMessage } from "../narrator/client";
import { fullPieceNames } from "../facts/narration";
import type { EvidencePacket, HumanLike } from "../../shared/types";

/**
 * The Luna Insights brief: one position's engine and human-move evidence rendered as the exact
 * prompt the model was fine-tuned on. Shared by the dataset pipeline (finetune/insights) and the
 * live app, so the runtime prompt can never drift from the training prompt.
 */
export type Phase = "opening" | "middlegame" | "endgame";

export const INSIGHTS_PROMPT_VERSION = "insights.v1";
export const FEATURES_VERSION = "insight-features.v1";
export type Side = "w" | "b";
/** Scores are from White's point of view, as everywhere else in the app. */
export interface InsightScore { cp: number | null; mate: number | null; winPct: number }
export interface InsightLine extends InsightScore { san: string; uci: string; pvSan: string[]; pvUci: string[] }
export interface InsightFeatures {
  version: typeof FEATURES_VERSION;
  puzzleId: string;
  phase: Phase;
  /** Metadata for analysis only: never rendered into the prompt (the runtime has no puzzle themes). */
  themes: string[];
  solution: string[];
  puzzleRating: number;
  fen: string;
  turn: Side;
  fullmove: number;
  rating: number;
  depth: number;
  engine: string;
  lastMove: { fenBefore: string; uci: string; san: string } | null;
  eval: InsightScore;
  lines: InsightLine[];
  /** Maia's human-move data; null above Maia-1's 1900 ceiling, where there is no human model. */
  human: { moves: { uci: string; san: string; prob: number }[]; flags: string[] } | null;
  facts: { side: Side; type: string; text: string; squares: string[] }[];
  threat: { fen: string; side: Side; san: string; pvSan: string[]; pvUci: string[]; swingPct: number } | null;
}

/** Live positions have no puzzle: same features, with the puzzle-only metadata left empty. */
export function featuresFromPacket(packet: EvidencePacket, human: HumanLike | null, rating: number, plies = 8): InsightFeatures {
  if (!Number.isFinite(rating)) throw new Error("A coaching rating is required");
  if (!packet.eval || !packet.lines.length) throw new Error("No engine lines for this position");
  const [, turn, , , , fullmove] = packet.position.fen.split(" ");
  const threat = packet.threats?.threatBefore;
  return {
    version: FEATURES_VERSION, puzzleId: "", phase: packet.position.phase, themes: [], solution: [], puzzleRating: 0,
    fen: packet.position.fen, turn: turn as Side, fullmove: Number(fullmove), rating, depth: packet.meta.depth, engine: packet.meta.engine,
    lastMove: packet.lastMove ? { fenBefore: packet.lastMove.fenBefore, uci: packet.lastMove.move.uci, san: packet.lastMove.move.san } : null,
    eval: { cp: packet.eval.cp, mate: packet.eval.mate, winPct: packet.eval.winPct },
    lines: packet.lines.map(l => ({ san: l.move.san, uci: l.move.uci, pvSan: l.pvSan.slice(0, plies), pvUci: l.pvUci.slice(0, plies), cp: l.score.cp, mate: l.score.mate, winPct: l.score.winPct })),
    human: human ? { moves: human.moves.map(m => ({ uci: m.uci, san: m.san, prob: Math.round(m.prob * 10) / 10 })), flags: human.flags } : null,
    facts: curateFacts(packet, human),
    threat: threat?.real && threat.threatMove && threat.fen && threat.pvSan?.length
      ? { fen: threat.fen, side: turn === "w" ? "b" : "w", san: threat.threatMove.san, pvSan: threat.pvSan.slice(0, plies), pvUci: (threat.pvUci ?? []).slice(0, plies), swingPct: Math.round((threat.swingPct ?? 0) * 10) / 10 }
      : null,
  };
}

const LEADING_SAN = /^(O-O-O|O-O|[KQRBN]?[a-h]?[1-8]?x?[a-h][1-8](?:=[QRBN])?[+#]?)\s/;
/**
 * Keeps notes a coach would use. Move-specific notes (forks, discovered attacks) survive only
 * when their move is in the engine lines or a likely human move, so the prose never praises a
 * move the lines don't back; numeric and always-true notes are dropped.
 */
export function curateFacts(packet: EvidencePacket, human: HumanLike | null): InsightFeatures["facts"] {
  const relevant = new Set([...packet.lines.flatMap(l => l.pvSan), ...(human?.moves ?? []).filter(m => m.prob >= 3).map(m => m.san)].map(s => s.replace(/[+#]$/, "")));
  const kept: (InsightFeatures["facts"][number] & { salience: number })[] = [];
  for (const f of [...packet.facts.w, ...packet.facts.b].sort((a, b) => b.salience - a.salience || a.id.localeCompare(b.id))) {
    let text = f.text;
    const san = LEADING_SAN.exec(text)?.[1];
    if (f.type === "only_move") { if (!san) continue; text = `${san} is the only good move; the alternatives are much worse.`; }
    else if (san && !relevant.has(san.replace(/[+#]$/, ""))) continue;
    if (f.type === "material" && /balance is (?:-|0 pawns)/.test(text)) continue;
    // One discovered-attack note per idea: many moves of the same piece open the same line.
    const idea = f.type === "discovered" && san ? text.slice(san.length) : undefined;
    if (idea && kept.some(k => k.type === "discovered" && k.text.endsWith(fullPieceNames(idea)))) continue;
    if (f.type === "pawn_structure" && /islands/.test(text)) continue;
    if (f.type === "king_safety" && /\b0 enemy attackers\b/.test(text) && !/\b0 shield pawns\b/.test(text)) continue;
    if (kept.some(k => k.text === text)) continue;
    kept.push({ side: f.side, type: f.type, text: fullPieceNames(text), squares: f.squares, salience: f.salience });
  }
  return kept.slice(0, 8).map(({ salience: _, ...f }) => f);
}

const name = (side: Side) => side === "w" ? "White" : "Black";
/** Coarse wording only: exact percentages never reach the prompt. Thresholds match the checker. */
export function assessment(score: InsightScore): string {
  if (score.mate !== null && score.mate !== 0) return `${score.mate > 0 ? "White" : "Black"} has a forced mate in ${Math.abs(score.mate)}`;
  const leader = score.winPct >= 50 ? "White" : "Black", edge = Math.max(score.winPct, 100 - score.winPct);
  return edge >= 90 ? `${leader} is winning` : edge >= 75 ? `${leader} is clearly better` : edge >= 60 ? `${leader} is slightly better` : "the position is roughly equal";
}
export function numbered(sans: string[], turn: Side, fullmove: number): string {
  let n = fullmove, side = turn;
  return sans.map((san, i) => {
    const text = side === "w" ? `${n}. ${san}` : i === 0 ? `${n}... ${san}` : san;
    if (side === "b") n++;
    side = side === "w" ? "b" : "w";
    return text;
  }).join(" ");
}

export const INSIGHTS_SYSTEM = [
  "You are Luna, a chess coach writing the Insights panel for one position.",
  "Explain what is going on: the key idea for the side to move, why the main line works, and what a player at the given rating is likely to play or miss.",
  "Use only the information given. Mention only moves that appear in it, written in SAN exactly as given, and describe pieces only on the squares it gives.",
  "Write 50 to 130 words of plain prose in one or two short paragraphs. No headings, lists, markdown or move numbers.",
  "Never quote percentages, evaluations in pawns, or search depth, and never mention engines, Stockfish, Maia, or 'the information'. Describe how popular a move is in words.",
  "Name concepts (pin, fork, back rank, passed pawn, opposition and so on) when the moves and notes support them; do not recite the whole position.",
  "Reply with the insight text only.",
].join(" ");

export function renderInsightPrompt(f: InsightFeatures): ChatMessage[] {
  const [best, ...alternatives] = f.lines;
  const human = f.human, top = human?.moves.filter(m => m.prob >= 3).slice(0, 4) ?? [];
  const lines = [
    `Phase: ${f.phase}`,
    `Side to move: ${name(f.turn)}`,
    `Player rating: about ${f.rating}`,
    ...(f.lastMove ? [`Previous move: ${name(f.turn === "w" ? "b" : "w")} played ${f.lastMove.san}`] : []),
    `Assessment: ${assessment(f.eval)}`,
    `Main line: ${numbered(best!.pvSan, f.turn, f.fullmove)}`,
    ...alternatives.map(l => `Alternative: ${l.san} (${assessment(l)})`),
    // Above Maia-1's range there is no human-move model: the section is left out, not guessed.
    ...(human ? [
      `What players rated about ${f.rating} choose here: ${top.map(m => `${m.san} (${Math.round(m.prob)}%)`).join(", ") || "no clear favourite"}`,
      ...(human.flags.includes("hard_to_find") ? [`Note: ${best!.san} is hard to find for players at this rating.`] : []),
      ...(human.flags.includes("popular_mistake") ? [`Note: the most popular move at this rating, ${human.moves[0]!.san}, is a mistake.`] : []),
    ] : []),
    ...(f.threat ? [`Threat to watch: if it were ${name(f.threat.side)}'s move, ${name(f.threat.side)} would play ${f.threat.san} (line: ${f.threat.pvSan.join(" ")}).`] : []),
    ...(f.facts.length ? ["Board notes:", ...f.facts.map(x => `- ${x.text}`)] : []),
  ];
  return [{ role: "system", content: `${INSIGHTS_PROMPT_VERSION}\n${INSIGHTS_SYSTEM}` }, { role: "user", content: lines.join("\n") }];
}
