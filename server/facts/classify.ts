import type { AnalysisResult, Classification, Color, Move } from "../../shared/types";
import { CLASSIFICATION_THRESHOLDS as thresholds } from "../../shared/constants";
import { forSide } from "../../shared/winprob";
export function classifyMove(loss: number, best: boolean, only: boolean): Classification {
  return best && only ? "only_move" : best || loss <= thresholds.best ? "best" : loss < thresholds.inaccuracy ? "good" : loss < thresholds.mistake ? "inaccuracy" : loss < thresholds.blunder ? "mistake" : "blunder";
}
export function classifyAnalysis(before: AnalysisResult, after: AnalysisResult, played: Move, color: Color) {
  if (!before.score || !after.score) throw new Error("Classification requires two scores");
  const winBefore = forSide(before.score, color).winPct, winAfter = forSide(after.score, color).winPct;
  const loss = Math.max(0, winBefore - winAfter), best = before.lines[0], second = before.lines[1];
  const only = !!best && !!second && forSide(best.score, color).winPct - forSide(second.score, color).winPct >= thresholds.blunder;
  const forcedMate = (result: AnalysisResult) => result.winner === color || (result.score?.mate !== null && result.score?.mate !== undefined && (color === "w" ? result.score.mate > 0 : result.score.mate < 0));
  const flags: "missed_mate"[] = forcedMate(before) && !forcedMate(after) ? ["missed_mate"] : [];
  return { winBefore, winAfter, loss, classification: classifyMove(loss, best?.move.uci === played.uci, only), flags };
}
