import type { Claim, EvidencePacket, ExplainRequest, Level } from "../../shared/types";
import type { ChatMessage } from "./client";
import type { VerificationContext } from "../facts/narration";
import { levels, renderTemplateNarration } from "./levels";
export const PROMPT_VERSION = "narrator.talk-aloud.v2";
export const systemPrompt = "You are a local chess coach thinking aloud with the learner. Write conversationally to the learner, step by step: name the played move, describe its verified immediate idea, walk through the supplied reply sequence, then finish with the better move and its verified purpose. Never guess intent. Code supplies all chess judgement. Use only the supplied coaching sentences and verified claims, verbatim; you may select sentences but never change their factual wording or move order. Use SAN exactly as supplied. Do not add moves, evaluations, tactics, squares or outcomes. Keep the reply and better-move ending of the suggested script. No headings, bullet lists, emoji or scolding. If the evidence does not explain an idea, say no more than it supports.";
const positionExample: [string, string] = ["Verified: White has 4 minor pieces on starting squares.", "Let's look at your pieces first. White has 4 minor pieces on starting squares. Takeaway: consider bringing your pieces into play."];
const moveExample: [string, string] = [
  "Verified coaching sentences: You played e4. You bring your pawn to e4. Look at the reply: Black plays a5, moving the pawn. Then: White plays a3, moving the pawn. Instead, try a3. You bring your pawn to a3. a3 is the engine's first choice. Keep this order; no tactical consequence is verified in this example.",
  "You played e4. You bring your pawn to e4. Look at the reply: Black plays a5, moving the pawn. Then: White plays a3, moving the pawn. Instead, try a3. You bring your pawn to a3. a3 is the engine's first choice.",
];
const examples: Record<Level, [string, string][]> = {
  beginner: [positionExample, moveExample], intermediate: [positionExample, moveExample], advanced: [positionExample, moveExample],
};
export function prefix(level: Level): ChatMessage[] {
  return [{ role: "system", content: `${PROMPT_VERSION}\n${systemPrompt}\nAt most ${levels[level].words} words. ${levels[level].style}` }, ...examples[level].flatMap(([user, assistant]): ChatMessage[] => [{ role: "user", content: user }, { role: "assistant", content: assistant }])];
}
export function renderBrief(packet: EvidencePacket, claims: Claim[], level: Level, request: ExplainRequest | undefined, context: VerificationContext): string {
  const guide = levels[level], verified = claims.filter(c => c.status === "verified");
  const lines = packet.lines.filter(l => request?.type !== "compare" || request.moves?.includes(l.move.uci)).slice(0, guide.lines);
  const missing = request?.type === "compare" && lines.length < 2 ? "Insufficient engine evidence to compare both requested moves. Say so; do not infer an outcome." : "";
  return [`Task: ${request?.type ?? "why_best"}. Level: ${level}. ${missing}`,
    request?.type === "follow_up" ? "Talk through only the supplied evidence. Free-text questions are not passed to the model; no answer beyond supplied evidence is supported." : "",
    `Verified claims:\n${verified.map(c => `${c.id}: ${c.text}`).join("\n")}`,
    `Suggested talk-aloud script (preserve the concrete sequence and ending):\n${renderTemplateNarration(packet, level, verified, request, context)}`,
    `Allowed coaching sentences:\n${context.coachingFacts(verified).join("\n")}`,
    `SAN lines:\n${lines.map(l => `L${l.rank}: ${l.pvSan.slice(0, guide.plies).join(" ")}`).join("\n")}`,
    `Fact sentences:\n${verified.filter(c => c.factId).slice(0, 3).map(c => c.text).join("\n")}`,
    `Limit: ${guide.words} words. ${guide.style}`].filter(Boolean).join("\n");
}

// Keep training/scoring requests byte-for-byte identical to the app's first attempt.
export const wrapperBrief = "Write only a general lead-in and one takeaway, 40 words total. No chess facts, evaluations, moves, squares, tactics or outcomes. Suggest comparing the verified ideas before choosing a move.";
export function draftMessages(packet: EvidencePacket, claims: Claim[], request: ExplainRequest, context: VerificationContext, hybrid = false, flagged: string[] = []): ChatMessage[] {
  return [...prefix(request.level), { role: "user", content: hybrid ? wrapperBrief : renderBrief(packet, claims, request.level, request, context) + (flagged.length ? `\nRemove these unsupported phrases and shorten if required:\n${flagged.join("\n")}` : "") }];
}
