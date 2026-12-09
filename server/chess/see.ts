import { PIECE_VALUES } from "../../shared/constants";
import type { Move, PieceType, Square } from "../../shared/types";
import { attacks, kingSafe, opposite, rank, type LocatedPiece } from "./attacks";

const value = (piece: PieceType) => piece === "k" ? 1000 : PIECE_VALUES[piece];
export function afterMove(pieces: readonly LocatedPiece[], move: Pick<Move, "from" | "to" | "promotion" | "flags">): LocatedPiece[] {
  const mover = pieces.find(p => p.square === move.from)!;
  const ep = move.flags.includes("enPassant") ? `${move.to[0]}${move.from[1]}` : undefined;
  return [...pieces.filter(p => p.square !== move.from && p.square !== move.to && p.square !== ep), { ...mover, square: move.to, type: move.promotion ?? mover.type }];
}

// Least-valuable legal capturers, recomputed occupancy for x-rays, then optional-capture backpropagation.
export function see(pieces: readonly LocatedPiece[], move: Pick<Move, "from" | "to" | "promotion" | "flags">): number {
  const mover = pieces.find(p => p.square === move.from);
  if (!mover) throw new Error("SEE needs a piece on the source square");
  if (move.flags.includes("castle")) return 0;
  const victim = pieces.find(p => p.square === move.to);
  if (victim?.color === mover.color || victim?.type === "k") throw new Error("Invalid SEE target");
  const gains = [(move.flags.includes("enPassant") ? 1 : victim ? value(victim.type) : 0) + (move.promotion ? value(move.promotion) - 1 : 0)];
  let board = afterMove(pieces, move), side = opposite(mover.color);
  if (!kingSafe(board, mover.color)) throw new Error("SEE move leaves its king in check");
  while (true) {
    const candidates = board.filter(p => p.color === side && attacks(board, p.square, move.to))
      .sort((a, b) => value(a.type) - value(b.type) || a.square.localeCompare(b.square));
    let next: LocatedPiece[] | undefined, promotionGain = 0;
    for (const p of candidates) {
      const promotion = p.type === "p" && [0, 7].includes(rank(move.to)) ? "q" as const : undefined;
      const trial = afterMove(board, { from: p.square, to: move.to, flags: ["capture"], ...(promotion ? { promotion } : {}) });
      if (kingSafe(trial, side)) { next = trial; promotionGain = promotion ? 8 : 0; break; }
    }
    if (!next) break;
    gains.push(value(board.find(p => p.square === move.to)!.type) + promotionGain - gains.at(-1)!);
    board = next; side = opposite(side);
    if (board.find(p => p.square === move.to)!.type === "k") break;
  }
  for (let i = gains.length - 1; i > 0; i--) gains[i - 1] = -Math.max(-gains[i - 1]!, gains[i]!);
  return gains[0]! || 0;
}
export function captureGains(pieces: readonly LocatedPiece[], target: Square): { from: Square; gain: number }[] {
  const victim = pieces.find(p => p.square === target);
  if (!victim || victim.type === "k") return [];
  return pieces.filter(p => p.color !== victim.color && attacks(pieces, p.square, target)).flatMap(p => {
    const promotion = p.type === "p" && [0, 7].includes(rank(target)) ? "q" as const : undefined;
    try { return [{ from: p.square, gain: see(pieces, { from: p.square, to: target, flags: ["capture"], ...(promotion ? { promotion } : {}) }) }]; }
    catch { return []; }
  });
}
