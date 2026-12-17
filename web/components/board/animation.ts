import type { Square } from "../../../shared/types";

export interface PieceMove { from: Square; to: Square; letter: string }
const squareAt = (row: number, file: number) => `${String.fromCharCode(97 + file)}${8 - row}` as Square;
const distance = (a: Square, b: Square) => Math.hypot(a.charCodeAt(0) - b.charCodeAt(0), Number(a[1]) - Number(b[1]));

/**
 * Works out which pieces slid between two boards (eight rank strings, "." for empty).
 * Pieces that vanished from a square are paired with the nearest square where the same piece
 * appeared; unmatched appearances (promotions, setups) and disappearances (captures) do not slide.
 */
export function diffBoards(previous: readonly string[] | null, next: readonly string[]): PieceMove[] {
  if (!previous || previous.length !== 8 || next.length !== 8) return [];
  const gone: { square: Square; letter: string }[] = [], came: { square: Square; letter: string }[] = [];
  for (let row = 0; row < 8; row++) for (let file = 0; file < 8; file++) {
    const before = previous[row]![file] ?? ".", after = next[row]![file] ?? ".";
    if (before === after) continue;
    if (before !== ".") gone.push({ square: squareAt(row, file), letter: before });
    if (after !== ".") came.push({ square: squareAt(row, file), letter: after });
  }
  const moves: PieceMove[] = [];
  for (const arrival of came) {
    let best = -1;
    for (let i = 0; i < gone.length; i++) {
      if (gone[i]!.letter !== arrival.letter) continue;
      if (best < 0 || distance(gone[i]!.square, arrival.square) < distance(gone[best]!.square, arrival.square)) best = i;
    }
    if (best < 0) continue;
    moves.push({ from: gone[best]!.square, to: arrival.square, letter: arrival.letter });
    gone.splice(best, 1);
  }
  return moves;
}

const count = (board: readonly string[]) => board.join("").replace(/\./g, "").length;
/** A capture sound when material left the board, a move sound when exactly one move's pieces slid. */
export function soundFor(previous: readonly string[] | null, next: readonly string[]): "move" | "capture" | null {
  if (!previous) return null;
  const moves = diffBoards(previous, next);
  if (count(next) < count(previous)) return "capture";
  return moves.length > 0 ? "move" : null;
}
