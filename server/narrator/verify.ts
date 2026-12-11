import type { VerificationContext } from "../facts/narration";
import type { Claim, EvidencePacket, PostCheck } from "../../shared/types";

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
export function postCheck(text: string, packet: EvidencePacket, claims: Claim[], context: VerificationContext): PostCheck {
  // Exact evidence sentences remain valid. New wording must parse completely into
  // board assertions; unsupported clauses/evaluations/intent still fail closed.
  const allowed = new Set([...neutral, ...context.coachingFacts(claims), ...claims.filter(c=>c.status === "verified" && c.at === "root").flatMap(c=>[c.text, c.text.replace(/\bforks\b/, "forks (attacks two targets at once)").replace(/\bpins\b/, "pins (restricts a piece shielding a more valuable target)").replace(/gives check\b/, "gives check (attacks the king)")]).map(s=>`At the start, ${s}`)]);
  for (const line of packet.lines) for (let plies = 1; plies <= line.pvSan.length; plies++) allowed.add(`Line ${line.rank}: ${line.pvSan.slice(0, plies).join(" ")}.`);
  const threat = packet.threats.threatBefore;
  if (threat.skipped) allowed.add(`The threat probe was skipped (${threat.skipped.replaceAll("_", " ")}).`);
  else if (!threat.real) allowed.add("No real threat was found by the supplied probe.");
  const boardCheck = context.boardProse();
  const rootOnly = new Set(claims.filter(c=>c.status === "verified" && c.at === "root" && !!c.factId).flatMap(c=>[c.text, c.text.replace(/\bforks\b/, "forks (attacks two targets at once)").replace(/\bpins\b/, "pins (restricts a piece shielding a more valuable target)").replace(/gives check\b/, "gives check (attacks the king)")]));
  const flagged = text.split(/(?<=[.!?])\s+|\n+/).filter(Boolean).filter(sentence => { const checked = boardCheck(sentence); return (checked === false || checked === null && (!allowed.has(sentence) || !boardCheck.atRoot() && rootOnly.has(sentence))) || context.moveRefs(sentence).unsupported.length > 0; });
  return { ok: flagged.length === 0, flagged };
}
