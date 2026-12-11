import { createHash } from "node:crypto";
import type { Claim, EvidencePacket, ExplainRequest } from "../shared/types";
import type { ChatMessage } from "../server/narrator/client";
import { Position } from "../server/chess/position";
import { verificationContext } from "../server/facts/narration";
import { selectClaims } from "../server/narrator/claims";
import { checkDraft } from "../server/narrator/explain";
import { claimSentence, renderTemplateNarration, wordCount } from "../server/narrator/levels";
import { draftMessages } from "../server/narrator/prompts";
import { verifyClaims } from "../server/narrator/verify";

export const hash = (value: string) => createHash("sha256").update(value).digest("hex");
// Ignore clocks for transpositions: the same board/turn/rights/en-passant never crosses splits.
export const fenKey = (fen: string) => Position.fromStrictFen(fen).fen().split(" ").slice(0, 4).join(" ");
export type Split = "train" | "val" | "test";
export const splitFor = (fen: string, seed: string): Split => {
  const bucket = parseInt(hash(seed + ":" + fenKey(fen)).slice(0, 8), 16) % 100;
  return bucket < 80 ? "train" : bucket < 90 ? "val" : "test";
};
export type Kind = "narrative" | "wrapper";
export interface Example {
  id: string; split: Split; source: string; kind: Kind; targetSource: "template" | "teacher";
  messages: ChatMessage[]; request: ExplainRequest; packet: EvidencePacket;
}
export function factsFor(packet: EvidencePacket, request: ExplainRequest) {
  const context = verificationContext(packet);
  const claims = verifyClaims(selectClaims(packet, request), context).filter(c => c.status === "verified");
  return { context, claims };
}
export function score(text: string, packet: EvidencePacket, request: ExplainRequest, kind: Kind = "narrative") {
  const { context, claims } = factsFor(packet, request);
  const result = checkDraft(text, packet, request, claims, context, kind === "wrapper");
  const unsupported = context.moveRefs(text).unsupported;
  const reasons = [...result.flagged, ...unsupported.map(m => `Unlinked move: ${m}`)];
  return { accepted: reasons.length === 0, reasons, words: wordCount(text) };
}

/** Candidate paraphrases deliberately do not extend the verifier's vocabulary. Most new
 * factual wordings will be discarded. Only existing definition/neutral variants survive. */
export function claimPhrasings(claim: Claim): string[] {
  return [...new Set([claim.text, claimSentence(claim, "beginner"), `At the start, ${claim.text}`, `Notice that ${claim.text}`, `Keep in mind: ${claim.text}`])];
}
const neutral = ["Focus on the verified ideas.", "Let's walk through your options."];
export function targets(packet: EvidencePacket, request: ExplainRequest, kind: Kind = "narrative") {
  const { context, claims } = factsFor(packet, request);
  if (kind === "wrapper") return { accepted: neutral.map(s => `${s} Takeaway: compare the verified ideas before choosing your move.`), rejected: 0, candidates: 2 };
  const template = renderTemplateNarration(packet, request.level, claims, request, context);
  const candidates = new Set([template, ...neutral.map(s => `${s} ${template}`)]);
  for (const claim of claims) for (const phrase of claimPhrasings(claim)) {
    if (template.includes(claim.text)) candidates.add(template.replace(claim.text, phrase));
    else candidates.add(`${template} ${phrase}`);
  }
  const accepted = [...candidates].filter(text => score(text, packet, request).accepted);
  return { accepted, rejected: candidates.size - accepted.length, candidates: candidates.size };
}
export function makeExample(packet: EvidencePacket, request: ExplainRequest, source: string, seed: string, target: string, kind: Kind = "narrative", targetSource: Example["targetSource"] = "template", split = splitFor(request.fen, seed)): Example {
  if (!score(target, packet, request, kind).accepted) throw new Error("Refusing an unverified target");
  const { context, claims } = factsFor(packet, request);
  const messages = [...draftMessages(packet, claims, request, context, kind === "wrapper"), { role: "assistant" as const, content: target }];
  return { id: hash(JSON.stringify([request, kind, messages])).slice(0, 24), split, source, kind, targetSource, messages, request, packet };
}

/** The app has no separate ChatFormatter: llama-server applies tokenizer.chat_template
 * from GGUF. This independent oracle covers its text-only LFM2 ChatML subset. */
export function formatLfm2(messages: ChatMessage[], generationPrompt = true): string {
  if (!messages.length || messages[0]!.role !== "system") throw new Error("Expected the runtime system message");
  return "<|startoftext|>" + messages.map(m => `<|im_start|>${m.role}\n${m.content}<|im_end|>\n`).join("") + (generationPrompt ? "<|im_start|>assistant\n" : "");
}
