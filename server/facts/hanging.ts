import { PIECE_VALUES } from "../../shared/constants";
import type { Fact } from "../../shared/types";
import { opposite } from "../chess/attacks";
import { captureGains } from "../chess/see";
import type { Position } from "../chess/position";
import { fact, forTurn, sideName } from "./common";

export function hangingFacts(position: Position): Fact[] {
  const board = position.pieces();
  return board.flatMap(p => {
    if (p.type === "k") return [];
    const gains = captureGains(board, p.square), defenders = position.defenders(p.square);
    const seeGain = Math.max(0, ...gains.map(g => g.gain));
    if (!gains.length || defenders.length && seeGain <= 0) return [];
    return [fact({ type: "hanging", side: p.color, squares: [p.square], pieces: [`${p.type.toUpperCase()}${p.square}`], salience: Math.min(100, 40 + 8 * PIECE_VALUES[p.type]),
      data: { square: p.square, piece: p.type, attackers: position.attackers(p.square, opposite(p.color)), defenders, seeGain },
      text: `${sideName(p.color)} ${p.type.toUpperCase()} on ${p.square} ${defenders.length ? `loses ${seeGain} pawns by exchange` : "is attacked and undefended"}.` })];
  });
}
export function trappedFacts(position: Position): Fact[] {
  const result: Fact[] = [];
  for (const p of position.pieces()) {
    if (p.type === "p" || p.type === "k" || !captureGains(position.pieces(), p.square).some(g => g.gain > 0)) continue;
    const turn = forTurn(position, p.color); if (!turn) continue;
    const escapes = turn.legalMoves().filter(m => m.from === p.square && turn.see(m) >= 0).map(m => m.to);
    if (!escapes.length) result.push(fact({ type: "trapped", side: p.color, squares: [p.square], pieces: [`${p.type.toUpperCase()}${p.square}`], salience: 55,
      data: { square: p.square, piece: p.type, escapes }, text: `${sideName(p.color)} ${p.type.toUpperCase()} on ${p.square} has no material-safe escape.` }));
  }
  return result;
}
