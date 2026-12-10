import type { Claim, EvidencePacket, ExplainRequest, Fact } from "../../shared/types";

export const allFacts = (p: EvidencePacket) => [...p.facts.w, ...p.facts.b].sort((a, b) => b.salience - a.salience || a.id.localeCompare(b.id));
export function selectClaims(packet: EvidencePacket, request: ExplainRequest): Claim[] {
  const result: Claim[] = [];
  const add = (claim: Pick<Claim, "type" | "params">, at = "root", factId?: string) => result.push({ ...claim, id: `c${result.length + 1}`, at, ...(factId ? { factId } : {}), status: "dropped", text: "", squares: [], arrows: [] } as Claim);
  if (request.type === "human_vs_engine" && packet.humanlike?.moves[0]) {
    const human = packet.humanlike.moves[0]; add({ type: "human_move", params: { move: human.uci, rating: packet.humanlike.rating, prob: human.prob } });
  }
  if (request.type === "why_mistake" || request.type === "why_good" || request.type === "human_vs_engine") {
    const p = packet.playedMove;
    if (p) add({ type: "played_move", params: { move: p.move.uci } });
    if (p?.facts.refutation) add({ type: "refutes", params: { played: p.move.uci, reply: p.facts.refutation.move.uci } });
    if (p && request.level === "advanced") add({ type: "eval_swing", params: { before: p.winBefore, after: p.winAfter } });
    if (request.type === "why_good" && p?.facts.createsThreat?.threatMove) add({ type: "threatens", params: { move: p.facts.createsThreat.threatMove.uci } }, "after_played");
  }
  if (request.type === "threat" && packet.threats.threatBefore.real && packet.threats.threatBefore.threatMove) add({ type: "threatens", params: { move: packet.threats.threatBefore.threatMove.uci } });
  if (request.type === "compare" && request.moves) add({ type: "compare_moves", params: { moves: request.moves } });
  else if (packet.lines[0]) add({ type: "best_move", params: { move: packet.lines[0].move.uci } });
  const fromFact = (f: Fact) => {
    switch (f.type) {
      case "hanging": add({ type: "hangs", params: { square: f.data.square, color: f.side } }, "root", f.id); break;
      case "pin": add({ type: "pins", params: f.data }, "root", f.id); break;
      case "fork": if (f.side === packet.position.turn) add({ type: "forks", params: { move: f.data.move.uci, targets: f.data.targets } }, "root", f.id); else add({ type: "position_fact", params: { fact: f } }, "root", f.id); break;
      case "trapped": add({ type: "trapped", params: { square: f.data.square } }, "root", f.id); break;
      case "pawn_structure": if (f.data.type === "passed" && f.squares[0]) { add({ type: "passed_pawn", params: { square: f.squares[0] } }, "root", f.id); break; } // fall through
      default: add({ type: "position_fact", params: { fact: f } }, "root", f.id);
    }
  };
  for (const f of allFacts(packet)) { if (result.length >= 6) break; fromFact(f); }
  return result.slice(0, 6);
}
