import { PIECE_VALUES } from "../../shared/constants";
import type { Fact, Move, Square } from "../../shared/types";
import { attacks, file, kingSafe, rank, squareAt } from "../chess/attacks";
import { afterMove, captureGains } from "../chess/see";
import type { Position } from "../chess/position";
import { fact, forTurn, pieceLabels, sideName } from "./common";

const worth = (type: keyof typeof PIECE_VALUES) => type === "k" ? 1000 : PIECE_VALUES[type];
export function lineFacts(position: Position): Fact[] {
  const pieces = position.pieces(), result: Fact[] = [];
  for (const p of pieces.filter(p => ["b", "r", "q"].includes(p.type))) {
    for (const [dx, dy] of [[1, 0], [-1, 0], [0, 1], [0, -1], [1, 1], [1, -1], [-1, 1], [-1, -1]] as const) {
      if (p.type === "b" && (!dx || !dy) || p.type === "r" && dx && dy) continue;
      const occupied = [];
      for (let n = 1; n < 8; n++) {
        const sq = squareAt(file(p.square) + dx * n, rank(p.square) + dy * n); if (!sq) break;
        const found = pieces.find(piece => piece.square === sq); if (found) occupied.push(found);
        if (occupied.length === 2) break;
      }
      const [front, back] = occupied;
      if (!front || !back || front.color === p.color || back.color === p.color) continue;
      const squares = [p.square, front.square, back.square], labels = pieceLabels(position, squares);
      if (worth(back.type) > worth(front.type)) result.push(fact({ type: "pin", side: p.color, squares, pieces: labels, salience: back.type === "k" ? 55 : 35,
        data: { pinner: p.square, pinned: front.square, target: back.square, absolute: back.type === "k" }, text: `${sideName(p.color)} ${p.type.toUpperCase()} on ${p.square} pins ${front.type.toUpperCase()} on ${front.square} to ${back.type.toUpperCase()} on ${back.square}.` }));
      if (back.type !== "k" && (worth(front.type) > worth(back.type) || front.type !== "p" && !position.defenders(back.square).length)) result.push(fact({ type: "skewer", side: p.color, squares, pieces: labels, salience: 50,
        data: { attacker: p.square, front: front.square, back: back.square }, text: `${sideName(p.color)} ${p.type.toUpperCase()} on ${p.square} skewers ${front.type.toUpperCase()} on ${front.square} and ${back.type.toUpperCase()} on ${back.square}.` }));
    }
  }
  return result;
}
export function discoveredByMove(position: Position, move: Move): Fact[] {
  const after = position.play(move.uci), beforePieces = position.pieces(), board = after.pieces();
  const result: Fact[] = [];
  for (const slider of board.filter(p => p.color === position.turn && ["b", "r", "q"].includes(p.type) && p.square !== move.to && p.square !== move.from && beforePieces.some(before => before.square === p.square && before.type === p.type))) {
    for (const target of board.filter(p => p.color !== position.turn)) {
      if (!attacks(board, slider.square, target.square) || attacks(beforePieces, slider.square, target.square)) continue;
      const squares = [move.from, move.to, slider.square, target.square];
      result.push(fact({ type: "discovered", side: position.turn, squares, pieces: pieceLabels(after, [slider.square, target.square]), salience: 60,
        data: { move, mover: move.from, slider: slider.square, target: target.square, isCheck: target.type === "k" }, text: `${move.san} opens ${slider.type.toUpperCase()} on ${slider.square} against ${target.type.toUpperCase()} on ${target.square}.` }));
    }
  }
  return result;
}
export function moveTactics(position: Position, onlyMove?: string): Fact[] {
  const result: Fact[] = [];
  for (const side of ["w", "b"] as const) {
    const turn = forTurn(position, side); if (!turn) continue;
    for (const move of turn.legalMoves()) {
      if (onlyMove && (side !== position.turn || move.uci !== onlyMove)) continue;
      const after = turn.play(move.uci), board = after.pieces(), forker = board.find(p => p.square === move.to)!;
      if (!move.flags.includes("castle") && !captureGains(board, move.to).some(g => g.gain > 0)) {
        const targets: Square[] = board.filter(p => p.color !== side && attacks(board, move.to, p.square) &&
          (p.type === "k" || worth(p.type) > worth(forker.type) || !after.defenders(p.square).length) &&
          (p.type === "k" || kingSafe(afterMove(board, { from: move.to, to: p.square, flags: ["capture"] }), side))).map(p => p.square);
        if (targets.length >= 2) result.push(fact({ type: "fork", side, squares: [move.from, move.to, ...targets], pieces: pieceLabels(after, [move.to, ...targets]), salience: 70,
          data: { move, forker: move.to, targets }, text: `${move.san} forks ${targets.join(" and ")}.` }));
      }
      result.push(...discoveredByMove(turn, move));
      if (side === position.turn && move.flags.includes("mate")) result.push(fact({ type: "mate_threat", side, squares: [move.from, move.to], pieces: pieceLabels(turn, [move.from]), salience: 100,
        data: { move, mateIn: 1, source: "legal" }, text: `${sideName(side)} can play ${move.san}, mate in one.` }));
    }
  }
  return result;
}
