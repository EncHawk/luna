import type { Square } from "../../../shared/types";
import type { BoardSound } from "./sounds";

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
/**
 * The sound for a board change. `lastMove` adds check, mate, castling and promotion, but only when this
 * change played it: stepping backwards shows an older last move, which must not sound again.
 */
export function moveSound(previous: readonly string[] | null, next: readonly string[], lastMove?: { uci: string; san: string }): BoardSound | null {
  const plain = soundFor(previous, next);
  if (!previous || !lastMove) return plain;
  const at = (board: readonly string[], square: string) => board[8 - Number(square[1])]?.[square.charCodeAt(0) - 97] ?? ".";
  const from = lastMove.uci.slice(0, 2), to = lastMove.uci.slice(2, 4);
  const played = at(previous, from) !== "." && at(next, from) === "." && at(previous, to) !== at(next, to);
  if (!played) return plain;
  if (lastMove.san.endsWith("#")) return "mate";
  if (lastMove.san.endsWith("+")) return "check";
  if (lastMove.uci.length > 4) return "promote";
  return lastMove.san.startsWith("O-O") ? "castle" : plain ?? "move";
}
/** A capture sound when material left the board, a move sound when exactly one move's pieces slid. */
export function soundFor(previous: readonly string[] | null, next: readonly string[]): "move" | "capture" | null {
  if (!previous) return null;
  const moves = diffBoards(previous, next);
  if (count(next) < count(previous)) return "capture";
  return moves.length > 0 ? "move" : null;
}
