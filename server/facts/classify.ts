import type { Classification } from "../../shared/types";
export function classifyMove(loss: number, best: boolean, only: boolean): Classification {
  return best && only ? "only_move" : best || loss <= 0.5 ? "best" : loss < 5 ? "good" : loss < 10 ? "inaccuracy" : loss < 15 ? "mistake" : "blunder";
}
