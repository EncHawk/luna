import { createHash } from "node:crypto";
import type { EvidencePacket, ExplainRequest } from "../shared/types";
import type { ChatMessage } from "../server/narrator/client";
import { Position } from "../server/chess/position";
import { verificationContext } from "../server/facts/narration";
import { selectClaims } from "../server/narrator/claims";
import { draftMessages } from "../server/narrator/prompts";
import { verifyClaims } from "../server/narrator/verify";
import { checkSelection, codeSelection, renderCoachingPlan } from "../server/narrator/render";
export const hash = (value: string) => createHash("sha256").update(value).digest("hex");
// Ignore clocks for transpositions: the same board/turn/rights/en-passant never crosses splits.
export const fenKey = (fen: string) => Position.fromStrictFen(fen).fen().split(" ").slice(0, 4).join(" ");
export type Split = "train" | "val" | "test";
export const splitFor = (fen: string, seed: string): Split => {
    const bucket = parseInt(hash(seed + ":" + fenKey(fen)).slice(0, 8), 16) % 100;
    return bucket < 80 ? "train" : bucket < 90 ? "val" : "test";
};
export const splitForFamily = (family: string, seed: string): Split => { const bucket = parseInt(hash(seed + ":family:" + family).slice(0, 8), 16) % 100; return bucket < 80 ? "train" : bucket < 90 ? "val" : "test"; };
export type Kind = "selection";
export interface Example {
    renderedExplanation:ReturnType<typeof renderCoachingPlan>;
    conceptFacts:{id:string;kind:string;required:boolean;data:Record<string,unknown>;phrasing:string[]}[];
    family: string;
    provenance: string;
    chatFormat: "gemma4";
    id: string;
    split: Split;
    source: string;
    kind: Kind;
    targetSource: "code" | "teacher";
    messages: ChatMessage[];
    request: ExplainRequest;
    packet: EvidencePacket;
}
const factCache = new WeakMap<EvidencePacket, Map<string, {
    context: ReturnType<typeof verificationContext>;
    claims: ReturnType<typeof verifyClaims>;
    plan: ReturnType<ReturnType<typeof verificationContext>["coachingPlan"]>;
}>>();
export function factsFor(packet: EvidencePacket, request: ExplainRequest) {
    const key = hash(JSON.stringify([packet, request])), cached = factCache.get(packet)?.get(key);
    if (cached)
        return cached;
    const context = verificationContext(packet), claims = verifyClaims(selectClaims(packet, request), context).filter(c => c.status === "verified");
    const result = { context, claims, plan: context.coachingPlan(request) };
    if (!factCache.has(packet))
        factCache.set(packet, new Map());
    factCache.get(packet)!.set(key, result);
    return result;
}
export function score(text: string, packet: EvidencePacket, request: ExplainRequest, _kind: Kind = "selection") {
    const { plan } = factsFor(packet, request), checked = checkSelection(text, plan);
    const rendered = checked.ok ? renderCoachingPlan(plan, checked.selection!) : undefined;
    return { accepted: checked.ok, reasons: checked.flagged, words: text.trim() ? text.trim().split(/\s+/).length : 0, factIds: checked.selection?.factIds ?? [], renderedText: rendered?.text ?? null };
}
// Code-order supervision is one deterministic JSON target per prompt. Wording
// variation belongs to the renderer, not inconsistent labels for the selector.
export function targets(packet: EvidencePacket, request: ExplainRequest) {
    const { plan } = factsFor(packet, request), target = JSON.stringify(codeSelection(plan));
    return { accepted: score(target, packet, request).accepted ? [target] : [], rejected: 0, candidates: 1 };
}
export function makeExample(packet: EvidencePacket, request: ExplainRequest, source: string, seed: string, target: string, kind: Kind = "selection", targetSource: Example["targetSource"] = "code", split = splitFor(request.fen, seed), family = fenKey(request.fen), provenance = source): Example {
    if (!score(target, packet, request).accepted)
        throw new Error("Refusing an invalid JSON selection target");
    const { context, claims,plan } = factsFor(packet, request), messages = [...draftMessages(packet, claims, request, context), { role: "assistant" as const, content: target }];
    return { renderedExplanation:renderCoachingPlan(plan,checkSelection(target,plan).selection), conceptFacts:plan.facts.filter(f=>typeof f.data.conceptKind==="string").map(f=>({id:f.id,kind:String(f.data.conceptKind),required:f.required,data:f.data,phrasing:f.variants.map(parts=>parts.map(p=>p.text).join(""))})), family, provenance, chatFormat: "gemma4", id: hash(JSON.stringify([request, kind, messages])).slice(0, 24), split, source, kind, targetSource, messages, request, packet };
}
/** The app has no separate ChatFormatter: llama-server applies tokenizer.chat_template
 * from GGUF. This independent oracle covers its text-only LFM2 ChatML subset. */
export function formatLfm2(messages: ChatMessage[], generationPrompt = true): string {
    if (!messages.length || messages[0]!.role !== "system")
        throw new Error("Expected the runtime system message");
    return "<|startoftext|>" + messages.map(m => `<|im_start|>${m.role}\n${m.content}<|im_end|>\n`).join("") + (generationPrompt ? "<|im_start|>assistant\n" : "");
}
/** Text-only, no-thinking subset of the canonical Gemma 4 chat template.
 * Kaggle asserts the downloaded tokenizer and GGUF apply-template agree exactly. */
export function formatGemma4(messages: ChatMessage[], generationPrompt = true): string {
    if (!messages.length || messages[0]!.role !== "system")
        throw new Error("Expected runtime system message");
    return "<bos>" + messages.map(m => `<|turn>${m.role === "assistant" ? "model" : m.role}\n${m.content.trim()}<turn|>\n`).join("") + (generationPrompt ? "<|turn>model\n" : "");
}
