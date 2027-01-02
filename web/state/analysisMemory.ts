import type { Color, Line, PositionView, Score } from "../../shared/types";

/** What the engine last said about a position, finished or not. */
export interface KnownAnalysis { lines: Line[]; depth: number; score: Score | null; multipv: number }

const LIMIT = 500;
const known = new Map<string, KnownAnalysis>();
/** Keeps the deepest (then widest) answer per position for this session, including searches cut short by the next move. */
export function rememberAnalysis(fen: string, next: KnownAnalysis) {
  if (!next.lines.length) return;
  const old = known.get(fen);
  if (old && (old.depth > next.depth || old.depth === next.depth && old.multipv > next.multipv)) return;
  known.delete(fen); known.set(fen, next);
  if (known.size > LIMIT) known.delete(known.keys().next().value!);
}
export const recallAnalysis = (fen: string): KnownAnalysis | null => known.get(fen) ?? null;
export const forgetAnalyses = () => known.clear();

/** The score of a line one move later: only a mate the mover is giving gets one move closer. */
function scoreAfter(score: Score, mover: Color): Score {
  const towards = score.mate !== null && score.mate !== 0 && (score.mate > 0) === (mover === "w");
  return towards ? { ...score, mate: score.mate! - Math.sign(score.mate!) } : score;
}
/** A played move the engine had already looked at: the rest of that line, one ply shallower, starts the new position. */
export function carryLine(parent: KnownAnalysis | null, uci: string, view: Pick<PositionView, "legalMoves" | "turn">): KnownAnalysis | null {
  const line = parent?.lines.find(l => l.pvUci[0] === uci), move = line && view.legalMoves.find(m => m.uci === line.pvUci[1]);
  if (!line || !move || line.depth < 2) return null;
  const score = scoreAfter(line.score, view.turn === "w" ? "b" : "w");
  return { depth: line.depth - 1, score, multipv: 1, lines: [{ rank: 1, move, score, depth: line.depth - 1, pvUci: line.pvUci.slice(1), pvSan: line.pvSan.slice(1) }] };
}
/** While a new search is still shallower than what is known, the known lines stay and only missing ones are filled in. */
export function mergeAnalysis(shown: KnownAnalysis | null, update: Omit<KnownAnalysis, "multipv">, multipv: number): Omit<KnownAnalysis, "multipv"> {
  if (!shown || update.depth >= shown.depth) return update;
  const extra = update.lines.filter(l => !shown.lines.some(s => s.pvUci[0] === l.pvUci[0]));
  return { depth: shown.depth, score: shown.score, lines: [...shown.lines, ...extra].slice(0, multipv).map((l, i) => ({ ...l, rank: i + 1 })) };
}
