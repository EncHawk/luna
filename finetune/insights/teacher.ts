import Anthropic from "@anthropic-ai/sdk";
import type { ChatMessage } from "../../server/narrator/client";
import { checkInsight, type CheckResult } from "./check";
import type { InsightFeatures } from "./features";

export const TEACHER_MODEL = "claude-sonnet-5-5";
export interface TeacherOptions { model: string; effort: "low" | "medium" | "high"; attempts: number }
export interface Draft { text: string; check: CheckResult; stop: string | null; servedBy: string; usage: { input: number; output: number } }
export interface TeacherResult { accepted: Draft | null; drafts: Draft[] }

/**
 * Asks the teacher for Insights prose, gated by the hardcoded checker. The teacher sees
 * exactly the student's prompt (no puzzle themes or solution), so the student is never
 * trained to say things it could not have known. Rejections are fed back for a retry.
 */
export async function teach(client: Anthropic, prompt: ChatMessage[], features: InsightFeatures, options: TeacherOptions, signal?: AbortSignal): Promise<TeacherResult> {
  const [system, ...rest] = prompt;
  if (system?.role !== "system") throw new Error("Insight prompt must start with its system message");
  const messages: Anthropic.Beta.BetaMessageParam[] = rest.map(m => ({ role: m.role as "user" | "assistant", content: m.content }));
  const drafts: Draft[] = [];
  for (let attempt = 0; attempt < options.attempts; attempt++) {
    const response = await client.beta.messages.create({
      model: options.model, max_tokens: 8000, system: system.content, messages,
      thinking: { type: "adaptive" }, output_config: { effort: options.effort },
      // Server-side fallback on a policy refusal; routed by refusal category.
      betas: ["server-side-fallback-2026-07-01"], fallbacks: "default",
    }, signal ? { signal } : undefined);
    const text = response.content.flatMap(b => b.type === "text" ? [b.text] : []).join("").trim();
    const check: CheckResult = response.stop_reason === "end_turn" ? checkInsight(text, features)
      : { ok: false, reasons: [`stop_reason ${response.stop_reason}`], words: 0 };
    const draft: Draft = { text, check, stop: response.stop_reason, servedBy: response.model, usage: { input: response.usage.input_tokens, output: response.usage.output_tokens } };
    drafts.push(draft);
    if (check.ok) return { accepted: draft, drafts };
    if (response.stop_reason !== "end_turn") break;
    messages.push({ role: "assistant", content: text }, { role: "user", content:
      `That draft failed these checks:\n${check.reasons.map(r => `- ${r}`).join("\n")}\nRewrite the whole insight so it passes. Reply with the insight text only.` });
  }
  return { accepted: null, drafts };
}
