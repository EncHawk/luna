import type { Color, ReviewPly } from "../../shared/types";
export function moveAccuracy(loss: number): number {
  // The rounded published coefficients yield 99.9999 at zero; preserve the exact endpoint.
  return loss <= 0 ? 100 : Math.max(0, Math.min(100, 103.1668 * Math.exp(-0.04354 * loss) - 3.1669));
}
export function gameAccuracy(plies: Pick<ReviewPly, "color" | "accuracy">[]): { white: number | null; black: number | null } {
  const mean = (side: Color) => { const moves = plies.filter(p => p.color === side); return moves.length ? moves.reduce((sum, p) => sum + p.accuracy, 0) / moves.length : null; };
  return { white: mean("w"), black: mean("b") };
}
