import type { EvidencePacket } from "../../shared/types";
import type { PrepNarration } from "../../shared/openings";
import type { VerificationContext } from "../facts/narration";
import { selectClaims } from "./claims";
import { postCheck, verifyClaims } from "./verify";

/** An extended deterministic walkthrough using the same independent verifier as talk-aloud. */
export function prepWalkthrough(packet: EvidencePacket, context: VerificationContext): PrepNarration {
  const claims = verifyClaims(selectClaims(packet, { fen: packet.position.fen, type: packet.playedMove ? "why_mistake" : "why_best", level: "advanced" }), context);
  const sentences: string[] = [];
  const played = packet.playedMove, best = packet.lines[0], fen = packet.position.fen;
  if (played && claims.some(c => c.type === "played_move" && c.status === "verified")) {
    sentences.push(`You played ${played.move.san}.`, context.movePurpose(fen, played.move.uci));
    const reply = played.facts.refutation;
    if (reply && claims.some(c => c.type === "refutes" && c.status === "verified")) {
      sentences.push(...context.walkLine(context.afterMoveFen(fen, played.move.uci), reply.pvUci, 8));
      sentences.push(context.lineOutcome(fen, [played.move.uci, ...reply.pvUci], 9, packet.position.turn));
    }
  } else if (best) {
    sentences.push(`Let's start with ${best.move.san}.`, context.movePurpose(fen, best.move.uci));
    sentences.push(...context.walkLine(context.afterMoveFen(fen, best.move.uci), best.pvUci.slice(1), 7));
    sentences.push(context.lineOutcome(fen, best.pvUci, 8, packet.position.turn));
  }
  sentences.push(...claims.filter(c => c.status === "verified").map(c => c.text));
  const text = [...new Set(sentences.filter(Boolean))].filter(sentence => postCheck(sentence, packet, claims, context).ok).join(" ");
  // Check the assembled text too: offsets and repeated SAN are resolved over the released text.
  if (!postCheck(text, packet, claims, context).ok) throw new Error("Prep narration failed verification");
  const refs = context.moveRefs(text);
  if (refs.unsupported.length) throw new Error("Prep narration contains ungrounded moves");
  return { text, moveRefs: refs.moveRefs };
}

export function prepAlternative(packet: EvidencePacket, rank: number, makeContext: (packet: EvidencePacket) => VerificationContext): PrepNarration {
  const line = packet.lines.find(line => line.rank === rank);
  if (!line) throw new Error("Missing alternative evidence");
  // Restrict linking to this PV: the same SAN can occur at different plies in another candidate.
  const { playedMove: _played, ...root } = packet;
  const evidence = { ...root, lines: [line] }, context = makeContext(evidence);
  const sentences = [...context.walkLine(packet.position.fen, line.pvUci, 8), context.movePurpose(packet.position.fen, line.move.uci), context.lineOutcome(packet.position.fen, line.pvUci, 8, packet.position.turn)].filter(Boolean);
  const text = sentences.filter(sentence => postCheck(sentence, evidence, [], context).ok).join(" ");
  if (!postCheck(text, evidence, [], context).ok) throw new Error("Alternative failed verification");
  const refs = context.moveRefs(text);
  if (refs.unsupported.length) throw new Error("Alternative contains ungrounded moves");
  return { text, moveRefs: refs.moveRefs };
}
