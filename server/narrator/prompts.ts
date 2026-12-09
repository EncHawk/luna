import type { Claim, EvidencePacket, ExplainRequest, Level } from "../../shared/types";
import type { ChatMessage } from "./client";
import { levels } from "./levels";
export const PROMPT_VERSION = "narrator.v1";
export const systemPrompt = "You are the mouth of a local chess coach. Code supplies all chess judgement. Write only the verified claims in the brief; never add an evaluation, tactic, move, square, piece location or outcome. Use SAN exactly as supplied. Address the learner as you. Lead with the answer, explain one idea, then give one takeaway sentence. No emoji, scolding, filler praise or new claims. If no concrete tactic is verified, describe only the positional facts supplied. When the played move differs from the best, explain what it missed first.";
const examples: Record<Level, [string, string][]> = {
  beginner: [["Verified: White has 2 minor pieces on starting squares.", "You still have two minor pieces on starting squares. Takeaway: consider bringing your pieces into play."], ["Verified: White material balance is 0 pawns.", "The material balance is equal. Takeaway: compare the verified ideas before choosing your move."]],
  intermediate: [["Verified: White has 2 minor pieces on starting squares.", "You can consider development with two minor pieces still on starting squares. Takeaway: consider improving their activity."], ["Verified: White material balance is 0 pawns.", "Material is balanced. Takeaway: use the supplied positional facts to compare your options."]],
  advanced: [["Verified: White has 2 minor pieces on starting squares.", "Two minor pieces remain on their starting squares. Takeaway: weigh development alongside the supplied continuation."], ["Verified: White material balance is 0 pawns.", "The material balance is equal. Takeaway: assess the supplied structural facts alongside the engine line."]],
};
export function prefix(level: Level): ChatMessage[] {
  return [{ role: "system", content: `${PROMPT_VERSION}\n${systemPrompt}\nAt most ${levels[level].words} words. ${levels[level].style}` }, ...examples[level].flatMap(([user, assistant]): ChatMessage[] => [{ role: "user", content: user }, { role: "assistant", content: assistant }])];
}
export function renderBrief(packet: EvidencePacket, claims: Claim[], level: Level, request?: ExplainRequest): string {
  const guide = levels[level], verified = claims.filter(c => c.status === "verified");
  const lines = packet.lines.filter(l => request?.type !== "compare" || request.moves?.includes(l.move.uci)).slice(0, guide.lines);
  const missing = request?.type === "compare" && lines.length < 2 ? "Insufficient engine evidence to compare both requested moves. Say so; do not infer an outcome." : "";
  return [`Task: ${request?.type ?? "why_best"}. Level: ${level}. ${missing}`,
    request?.type === "follow_up" ? "Provide an evidence-only summary. Free-text questions are not passed to the model; no answer beyond supplied evidence is supported." : "",
    `Verified claims:\n${verified.map(c => `${c.id}: ${c.text}`).join("\n")}`,
    `SAN lines:\n${lines.map(l => `L${l.rank}: ${l.pvSan.slice(0, guide.plies).join(" ")}`).join("\n")}`,
    `Fact sentences:\n${verified.filter(c => c.factId).slice(0, 3).map(c => c.text).join("\n")}`,
    `Limit: ${guide.words} words. ${guide.style}`].filter(Boolean).join("\n");
}
