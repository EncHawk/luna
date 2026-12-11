import type { Claim, EvidencePacket } from "../../shared/types";
import { Position } from "../chess/position";
const names: Record<string, string> = { p: "pawn", n: "knight", b: "bishop", r: "rook", q: "queen", k: "king" };

/** Factual coaching sentences generated from independently replayed evidence, not guessed intent. */
export function afterMoveFen(fen: string, uci: string) { return Position.fromStrictFen(fen).play(uci).fen(); }

export function movePurpose(fen: string, uci: string): string {
  const p = Position.fromStrictFen(fen), move = p.legalMoves().find(m => m.uci === uci);
  if (!move) return "";
  if (move.flags.includes("mate")) return "This delivers checkmate.";
  if (move.flags.includes("check")) return "The immediate idea is to give check, attacking the king.";
  if (move.captured) return `The immediate idea is to capture the ${names[move.captured]}.`;
  if (move.flags.includes("castle")) return "The idea is to castle, moving your king and rook together.";
  const after = p.play(uci), targets = after.pieces().filter(piece => piece.color !== p.turn && after.attackers(piece.square, p.turn).includes(move.to));
  if (targets[0]) return `The immediate idea is to attack the ${names[targets[0].type]} on ${targets[0].square}.`;
  return `You bring your ${names[p.pieces().find(piece => piece.square === move.from)!.type]} to ${move.to}.`;
}
export function walkLine(fen: string, line: string[], plies: number): string[] {
  const sentences: string[] = [];
  let p = Position.fromStrictFen(fen);
  try {
    for (const [i, uci] of line.slice(0, plies).entries()) {
      const move = p.legalMoves().find(m => m.uci === uci); if (!move) break;
      const side = p.turn === "w" ? "White" : "Black";
      const action = move.flags.includes("mate") ? "delivering checkmate" : move.captured ? `capturing the ${names[move.captured]}` : move.flags.includes("check") ? "giving check" : `moving the ${names[p.pieces().find(piece => piece.square === move.from)!.type]}`;
      sentences.push(`${i === 0 ? "Look at the reply" : "Then"}: ${side} plays ${move.san}, ${action}.`);
      p = p.play(uci);
    }
  } catch {}
  return sentences;
}
export function lineOutcome(fen: string, line: string[], plies: number, side: "w" | "b"): string {
  try {
    const root = Position.fromStrictFen(fen); let p = root;
    for (const uci of line.slice(0, plies)) p = p.play(uci);
    const gain = (p.material().balance - root.material().balance) * (side === "w" ? 1 : -1);
    if (p.status().checkmate) return "That continuation ends in checkmate.";
    if (gain < 0) return `By this point, you have lost ${Math.abs(gain)} pawns of material on balance.`;
    if (gain > 0) return `By this point, you have gained ${gain} pawns of material on balance.`;
  } catch {}
  return "";
}
export function coachingFacts(packet: EvidencePacket, claims: Claim[]): string[] {
  const fen = packet.position.fen, result = claims.filter(c => c.status === "verified").flatMap(c => [c.text, c.text.replace(/\bforks\b/, "forks (attacks two targets at once)").replace(/\bpins\b/, "pins (restricts a piece shielding a more valuable target)").replace(/gives check\b/, "gives check (attacks the king)")]);
  const played = packet.playedMove;
  const root = Position.fromStrictFen(fen);
  if (played) {
    result.push(`You played ${root.legalMoves().find(m=>m.uci===played.move.uci)?.san}.`, movePurpose(fen, played.move.uci));
    if (played.winBefore > played.winAfter) result.push("The engine gives your move a lower expected score than its first choice.");
    const refutation = played.facts.refutation;
    if (refutation) {
      try {
        const after = Position.fromStrictFen(fen).play(played.move.uci).fen();
        result.push(...walkLine(after, refutation.pvUci, 12));
        for (let i = 1; i <= 12; i++) result.push(lineOutcome(fen, [played.move.uci, ...refutation.pvUci], i + 1, packet.position.turn));
      } catch {}
    }
  }
  for (const line of packet.lines) {
    const san = root.legalMoves().find(m=>m.uci===line.move.uci)?.san;
    if (!san) continue;
    result.push(`Instead, try ${san}.`, `Let's start with ${san}.`, movePurpose(fen, line.move.uci), ...walkLine(fen, line.pvUci, 12));
    for (let i = 1; i <= 12; i++) result.push(lineOutcome(fen, line.pvUci, i, packet.position.turn));
  }
  return result.filter(Boolean).flatMap(s => s.startsWith("Then:") ? [s, s.replace("Then:", "Look at the reply:")] : s.startsWith("Look at the reply:") ? [s, s.replace("Look at the reply:", "Then:")] : [s]);
}
