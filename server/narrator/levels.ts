import type { Claim, EvidencePacket, ExplainRequest, Level } from "../../shared/types";
export const levels = {
  beginner: { words: 90, lines: 1, plies: 4, style: "Use piece names. Define a fork as attacking two targets, a pin as restricting a piece shielding a more valuable target, and check as an attack on the king on first use." },
  intermediate: { words: 150, lines: 2, plies: 8, style: "Use tactical and positional terms without definitions." },
  advanced: { words: 220, lines: 3, plies: 8, style: "Structure, plans and supplied evaluation numbers are allowed." },
} as const;
export const wordCount = (text: string) => text.trim() ? text.trim().split(/\s+/).length : 0;
export function withinLimit(text: string, level: Level, limit: number = levels[level].words): string {
  let result = "";
  for (const sentence of text.split(/(?<=[.!?])\s+|\n+/).filter(Boolean)) {
    if (wordCount(`${result} ${sentence}`) > limit) break;
    result += (result ? " " : "") + sentence;
  }
  return result;
}
export function claimSentence(claim: Claim, level: Level) {
  let text = claim.text;
  if (level === "beginner") text = text.replace(/\bforks\b/, "forks (attacks two targets at once)").replace(/\bpins\b/, "pins (restricts a piece shielding a more valuable target)").replace(/gives check\b/, "gives check (attacks the king)");
  return text;
}
export function renderHybridNarration(claims: Claim[], level: Level): string {
  return withinLimit(claims.filter(c => c.status === "verified").map(c => claimSentence(c, level)).join(" "), level, levels[level].words - 40);
}
export function renderTemplateNarration(packet: EvidencePacket, level: Level, claims: Claim[], request?: ExplainRequest): string {
  const style = levels[level];
  const verified = claims.filter(c => c.status === "verified");
  const answers = verified.filter(c => !c.factId), observations = verified.filter(c => c.factId);
  const facts = [...answers.slice(0, 1), ...observations.slice(0, 1), ...answers.slice(1, 3), ...observations.slice(1, 2)].map(c => claimSentence(c, level));
  const lines = packet.lines.filter(l => request?.type !== "compare" || request.moves?.includes(l.move.uci));
  const lineText = lines.slice(0, style.lines).map(l => `Line ${l.rank}: ${l.pvSan.slice(0, style.plies).join(" ")}.`).join(" ");
  const threat = request?.type === "threat" && !claims.some(c => c.type === "threatens" && c.status === "verified")
    ? packet.threats.threatBefore.skipped ? `The threat probe was skipped (${packet.threats.threatBefore.skipped.replaceAll("_", " ")}).` : "No real threat was found by the supplied probe." : "";
  const scope = request?.type === "follow_up" ? "This answer covers only the supplied facts and engine lines." : "";
  const takeaway = "Takeaway: compare the verified ideas before you choose your move.";
  const body = withinLimit([threat, scope, ...facts, lineText].filter(Boolean).join(" "), level, style.words - wordCount(takeaway));
  return `${body || "There is no verified continuation here."} ${takeaway}`;
}
