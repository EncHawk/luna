import type { Color, Score, UciScore } from "./types";

export function winPct(score: UciScore, wdl?: [number, number, number]): number {
  if (score.mate !== undefined) return score.mate > 0 ? 100 : 0;
  return wdl ? (wdl[0] + wdl[1] / 2) / 10 : 100 / (1 + Math.exp(-0.00368208 * score.cp));
}
export function forSide(score: Score, color: Color): Score {
  if (color === "w") return score;
  return { cp: score.cp === null ? null : -score.cp, mate: score.mate === null ? null : -score.mate,
    winPct: 100 - score.winPct, ...(score.wdl ? { wdl: [score.wdl[2], score.wdl[1], score.wdl[0]] as [number, number, number] } : {}) };
}

export function moveAccuracy(loss: number): number {
  // Preserve the exact endpoint despite rounding in the published coefficients.
  return loss <= 0 ? 100 : Math.max(0, Math.min(100, 103.1668 * Math.exp(-0.04354 * loss) - 3.1669));
}
