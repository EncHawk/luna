import type { Claim, EvidencePacket, ExplainRequest, Level } from "../../shared/types";
import type { ChatMessage } from "./client";
import type { VerificationContext } from "../facts/narration";
import { levels, renderTemplateNarration } from "./levels";
export const PROMPT_VERSION = "narrator.board-context.v3";
export const systemPrompt = "You are a local chess coach thinking aloud with the learner. Write conversationally, step by step: name their played move, describe its verified immediate board effect (never guessed intent), walk through the supplied replies IN ORDER, then finish with the better move and why. Code verifies every sentence. You may phrase board facts naturally using these checked forms: White's rook is on d1; The rook on d1 attacks the queen on d5; The rook on d1 is hanging/undefended/attacked; White is in check; White has 2 rooks; White is 4 pawns ahead in material; Rxd5 captures the queen. Name squares and colors. Each sentence must contain one complete factual statement. For a future board fact write 'After 4 plies of line 1, ...' or 'After 4 plies of the refutation, ...'. Refutation counts start AFTER the user's move. Unscoped board facts refer to the current narrated board; 'At the start, ...' refers to the root. For moves use 'You played SAN.', 'Black replies with SAN.', 'Then White plays SAN.' and 'Instead, try SAN.'. Use ONLY supplied moves, exactly in SAN and in order. Use the suggested script if uncertain; do not concatenate the entire fact inventory. Engine judgements and numbers must keep their supplied wording. No invented evaluations, speculative intent, unproven causal benefits, headings, bullets or scolding. Keep the concrete continuation and better-move ending.";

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
    context.boardContext(guide.plies, guide.lines),
    `Verified claims:\n${verified.map(c => `${c.id}: ${c.text}`).join("\n")}`,
    `Suggested talk-aloud script (preserve the concrete sequence and ending):\n${renderTemplateNarration(packet, level, verified, request, context)}`,

    `SAN lines:\n${lines.map(l => `L${l.rank}: ${l.pvSan.slice(0, guide.plies).join(" ")}`).join("\n")}${packet.playedMove?.facts.refutation ? `\nRefutation (after ${packet.playedMove.move.san}): ${packet.playedMove.facts.refutation.pvSan.slice(0, guide.plies).join(" ")}` : ""}`,
    `Fact sentences:\n${verified.filter(c => c.factId).slice(0, 3).map(c => c.text).join("\n")}`,
    `Limit: ${guide.words} words. ${guide.style}`].filter(Boolean).join("\n");
}

// Keep training/scoring requests byte-for-byte identical to the app's first attempt.
export const wrapperBrief = "Write only a general lead-in and one takeaway, 40 words total. No chess facts, evaluations, moves, squares, tactics or outcomes. Suggest comparing the verified ideas before choosing a move.";
export function draftMessages(packet: EvidencePacket, claims: Claim[], request: ExplainRequest, context: VerificationContext, hybrid = false, flagged: string[] = []): ChatMessage[] {
  return [...prefix(request.level), { role: "user", content: hybrid ? wrapperBrief : renderBrief(packet, claims, request.level, request, context) + (flagged.length ? `\nRemove these unsupported phrases and shorten if required:\n${flagged.join("\n")}` : "") }];
}
