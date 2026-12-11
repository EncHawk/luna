import { Position } from "../chess/position";
import type { EvidencePacket } from "../../shared/types";
import { hangingFacts } from "./hanging";
import { computeFacts } from "./index";
import { lineFacts } from "./tactics";

export const pieceNames: Record<string, string> = { p: "pawn", n: "knight", b: "bishop", r: "rook", q: "queen", k: "king" };
export function positionSummary(p: Position) {
  const pieces = p.pieces(), material = p.material(), hanging = hangingFacts(p), pins = lineFacts(p).filter(f => f.type === "pin");
  const threatened = pieces.flatMap(piece => {
    const enemies = p.attackers(piece.square, piece.color === "w" ? "b" : "w"), defenders = p.defenders(piece.square);
    if (!enemies.length && !pins.some(f => f.squares.includes(piece.square))) return [];
    return [`${piece.color}${piece.type.toUpperCase()}${piece.square}:a${enemies.length}/d${defenders.length}${hanging.some(f => f.squares.includes(piece.square)) ? "/hanging" : ""}`];
  });
  return { material, threatened, pins, check: p.status().check ? (p.turn === "w" ? "White" : "Black") : "none", hanging };
}
export function replay(fen: string, line: string[], plies = line.length) {
  let p = Position.fromStrictFen(fen);
  if (!Number.isInteger(plies) || plies < 0 || plies > line.length) throw new Error("Missing supplied PV ply");
  for (const uci of line.slice(0, plies)) p = p.play(uci);
  return p;
}
export function boardContext(packet: EvidencePacket, plies: number, lineCount: number): string {
  const p = Position.fromStrictFen(packet.position.fen), s = positionSummary(p), fields = p.fen().split(" ");
  let last = "unknown (not recoverable from FEN)";
  if (packet.lastMove) { const prior = Position.fromStrictFen(packet.lastMove.fenBefore); if (prior.play(packet.lastMove.move.uci).fen() === p.fen()) last = prior.legalMoves().find(m=>m.uci===packet.lastMove!.move.uci)!.san; }
  const root = [
    `FEN ${p.fen()}`,
    `Turn ${p.turn === "w" ? "White" : "Black"}; castling ${fields[2]}; en-passant ${fields[3]}; last move before FEN ${last}.${packet.playedMove ? ` Move under review ${packet.playedMove.move.san} (${packet.playedMove.move.uci}).` : ""}`,
    ...(["w", "b"] as const).map(side => `${side === "w" ? "White" : "Black"}: ${p.pieces().filter(piece => piece.color === side).sort((a,b)=>a.square.localeCompare(b.square)).map(piece => piece.type.toUpperCase()+piece.square).join(" ")}`),
    `Material points W${s.material.white}/B${s.material.black}; W-B ${s.material.balance}; check ${s.check}.`,
    `Contacts (a=enemy attackers,d=friendly defenders): ${s.threatened.join(" ") || "none"}.`,
    `Pins: ${s.pins.map(f => `${f.squares.join("/")}`).join(" ") || "none"}.`,
  ];
  // Preserve the complete board and contact table; bound optional facts, not piece placement.
  const facts = computeFacts(p).sort((a,b)=>b.salience-a.salience||a.id.localeCompare(b.id));
  let block = root.join("\n");
  for (const fact of facts) { const extra = `\n${fact.id} ${fact.text}`; if (block.length + extra.length > 1900) break; block += extra; }
  const endings: string[] = [];
  if (plies > 3) {
    const add = (label: string, fen: string, line: string[]) => {
      try {
        const count = Math.min(plies, line.length), end = replay(fen, line, count), summary = positionSummary(end);
        endings.push(`${label} after ${count} plies: material W${summary.material.white}/B${summary.material.black} (W-B change ${summary.material.balance - p.material().balance}); check ${summary.check}; contacts ${summary.threatened.slice(0,3).join(" ") || "none"}; pins ${summary.pins.slice(0,1).map(f=>f.squares.join("/")).join(" ") || "none"}.`);
      } catch { /* Illegal PVs are never described. */ }
    };
    for (const line of packet.lines.slice(0,lineCount)) add(`Line ${line.rank}`, p.fen(), line.pvUci);
    if (packet.playedMove?.facts.refutation) add("Refutation (starting after your move)", p.play(packet.playedMove.move.uci).fen(), packet.playedMove.facts.refutation.pvUci);
  }
  return `ROOT BOARD (all squares, geometric contacts; hanging uses SEE):\n${block}` + (endings.length ? `\nPV END BOARDS (state the line and ply when referring to these):\n${endings.join("\n")}` : "");
}
export function pieceAt(p: Position, square: string, name: string, color?: string) {
  return p.pieces().find(piece => piece.square === square && pieceNames[piece.type] === name.toLowerCase() && (!color || piece.color === (color.toLowerCase() === "white" ? "w" : "b")));
}
