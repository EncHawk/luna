import type { Claim, EvidencePacket, ExplainRequest, Level } from "../../shared/types";
import type { VerificationContext } from "../facts/narration";
import type { ChatMessage } from "./client";
import { codeSelection, selectionSchema } from "./render";
export const PROMPT_VERSION = "narrator.concept-selection.v2";
export const systemPrompt = "You select emphasis for a chess lesson. Return ONLY JSON: {\"factIds\":[\"ID\",...]}. Select and order up to 10 optional fact IDs from the supplied inventory. Prefer new chess concepts, concrete consequences and relevant endpoint facts for the learner's level. Do not write prose, invent IDs, repeat IDs, or include required facts. Code writes every explanation and preserves its required sections. You may return an empty array if no optional fact adds value.";
export function prefix(_level: Level): ChatMessage[] { return [{ role: "system", content: `${PROMPT_VERSION}\n${systemPrompt}` }]; }
export function renderBrief(packet: EvidencePacket, _claims: Claim[], level: Level, request: ExplainRequest | undefined, context: VerificationContext) {
    const plan = context.coachingPlan({ ...request, fen: packet.position.fen, level, type: request?.type ?? "why_best" });
    return JSON.stringify({ task: request?.type ?? "why_best", level, fen: plan.fen, horizon: plan.horizon, required: plan.facts.filter(f => f.required).map(f => ({ id: f.id, kind: f.kind, section: f.section, data: f.data })), optional: plan.facts.filter(f => !f.required).map(f => ({ id: f.id, kind: f.kind, section: f.section, priority: f.priority, data: f.data })), codeOrder: codeSelection(plan).factIds, schema: selectionSchema(plan) });
}
export function draftMessages(packet: EvidencePacket, claims: Claim[], request: ExplainRequest, context: VerificationContext): ChatMessage[] { return [...prefix(request.level), { role: "user", content: renderBrief(packet, claims, request.level, request, context) }]; }
