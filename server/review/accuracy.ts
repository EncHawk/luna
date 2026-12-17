import type { Color, ReviewPly } from "../../shared/types";
export { moveAccuracy } from "../../shared/winprob";
export function gameAccuracy(plies: Pick<ReviewPly, "color" | "accuracy">[]): { white: number | null; black: number | null } {
  const mean = (side: Color) => { const moves = plies.filter(p => p.color === side); return moves.length ? moves.reduce((sum, p) => sum + p.accuracy, 0) / moves.length : null; };
  return { white: mean("w"), black: mean("b") };
}
