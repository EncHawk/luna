import type { Position } from "./position";
/** A transparent plausibility heuristic, never a claim about human move frequency. */
export function naturalCandidate(position: Position, exclude: readonly string[]) {
  return position.legalMoves().filter(move => !exclude.includes(move.uci)).map(move => {
    const piece = position.pieces().find(piece => piece.square === move.from)!;
    const value = (move.captured ? 8 : 0) + (move.flags.includes("check") ? 6 : 0)
      + (["n", "b"].includes(piece.type) ? 4 : piece.type === "q" ? 3 : piece.type === "p" ? 2 : 0)
      + (position.see(move) < 0 ? 5 : 0);
    return { move, value };
  }).sort((a, b) => b.value - a.value || a.move.uci.localeCompare(b.move.uci))[0]?.move;
}
