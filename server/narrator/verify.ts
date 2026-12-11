import type { VerificationContext } from "../facts/narration";
import type { Claim, EvidencePacket, PostCheck } from "../../shared/types";
import { buildMoveRefs } from "./move-refs";
import { coachingFacts } from "./coaching";

export function verifyClaims(claims: Claim[], context: VerificationContext): Claim[] {
  let principle = false;
  return claims.map(c => {
    if (c.type === "principle") {
      if (principle) return { ...c, status: "dropped", reason: "Only one principle is allowed" };
      principle = true; return { ...c, status: "principle", text: c.params.text };
    }
    const result = context.verify(c);
    return result ? { ...c, ...result, status: "verified" } : { ...c, text: "", status: "dropped", reason: "Independent verification failed" };
  });
}

const neutral = [
  "Let's look at your pieces first.", "Let's look at development first.", "Let's walk through your options.",
  "Focus on the verified ideas.", "There is no verified continuation here.",
  "No verified explanation is available.", "No verified continuation is available.",
  "This answer covers only the supplied facts and engine lines.",
  "Takeaway: consider bringing your pieces into play.", "Takeaway: consider improving their activity.",
  "Takeaway: weigh development alongside the supplied continuation.", "Takeaway: compare the options.",
  "Takeaway: compare the options before choosing your move.", "Takeaway: inspect the legal moves.",
  "Takeaway: walk through the reply before you choose your move.",
  "Takeaway: compare the verified ideas before choosing your move.",
];
export function postCheck(text: string, packet: EvidencePacket, claims: Claim[]): PostCheck {
  // Validate entire factual sentences, not just familiar move/square vocabulary. A model
  // cannot turn a verified capture into an invented win, plan or causal explanation.
  const allowed = new Set([...neutral, ...coachingFacts(packet, claims)]);
  for (const line of packet.lines) for (let plies = 1; plies <= line.pvSan.length; plies++) allowed.add(`Line ${line.rank}: ${line.pvSan.slice(0, plies).join(" ")}.`);
  const threat = packet.threats.threatBefore;
  if (threat.skipped) allowed.add(`The threat probe was skipped (${threat.skipped.replaceAll("_", " ")}).`);
  else if (!threat.real) allowed.add("No real threat was found by the supplied probe.");
  const flagged = text.split(/(?<=[.!?])\s+|\n+/).filter(Boolean).filter(sentence => !allowed.has(sentence) || buildMoveRefs(sentence, packet).unsupported.length > 0);
  return { ok: flagged.length === 0, flagged };
}
