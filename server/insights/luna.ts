import type { ChatMessage, ModelRuntime } from "../narrator/client";
import { buildMoveRefs, moveSources } from "../facts/move-refs";
import type { EvidencePacket, HumanLike, MoveRef } from "../../shared/types";
import type { LunaCheck, LunaEvent, LunaTurn } from "../../shared/luna";
import { checkInsight } from "./check";
import { assessment, featuresFromPacket, renderInsightPrompt, type InsightFeatures } from "./features";

/** One position's evidence, kept so follow-up questions never rerun the engines. */
export interface LunaBrief { packet: EvidencePacket; human: HumanLike | null; features: InsightFeatures; messages: ChatMessage[] }
interface Options { maxTokens: number; temperature: number }

// A reply to a follow-up question is not an insight: its length and whether it names the best
// move are free, but every move, square, piece placement and evaluation claim is still checked.
const INSIGHT_ONLY = /^(?:length |does not name the best move)/;
export function checkReply(text: string, features: InsightFeatures, kind: "insight" | "reply"): LunaCheck {
  const result = checkInsight(text, features), reasons = kind === "insight" ? result.reasons : result.reasons.filter(r => !INSIGHT_ONLY.test(r));
  return { ok: reasons.length === 0, reasons };
}

const words = (text: string) => new Set(text.toLowerCase().match(/[a-z0-9+#=-]+/g) ?? []);
/** Near-identical answers: the same opening or most of the same words. */
export function repeats(earlier: string, text: string): boolean {
  if (!text) return false;
  if (earlier.slice(0, 80).trim() === text.slice(0, 80).trim()) return true;
  const a = words(earlier), b = words(text);
  let shared = 0; for (const w of b) if (a.has(w)) shared++;
  return shared / Math.max(1, new Set([...a, ...b]).size) >= 0.7;
}

/**
 * Luna, the fine-tuned Insights model, talking about one position. The brief is the exact prompt
 * Luna was trained on; every answer is checked against it and its moves become hover-board links.
 */
export class LunaInsights {
  private briefs = new Map<string, LunaBrief>();
  constructor(readonly runtime: ModelRuntime, private readonly options: Options = { maxTokens: 320, temperature: 0.3 }) {}

  brief(key: string, packet: EvidencePacket, human: HumanLike | null, rating: number): LunaBrief {
    const cached = this.briefs.get(key);
    if (cached) return cached;
    const features = featuresFromPacket(packet, human, rating);
    const brief = { packet, human, features, messages: renderInsightPrompt(features) };
    this.briefs.set(key, brief);
    if (this.briefs.size > 64) this.briefs.delete(this.briefs.keys().next().value!);
    return brief;
  }
  cachedBrief(key: string) { return this.briefs.get(key); }

  moveRefs(text: string, brief: LunaBrief): MoveRef[] {
    const fen = brief.packet.position.fen;
    const human = (brief.human?.moves ?? []).map(m => ({ fen, line: [m.uci], role: "better" as const }));
    const refs = buildMoveRefs(text, brief.packet, human).moveRefs;
    // A bare pawn push ("f4") reads like a square, so the shared matcher skips it outside move prose.
    // Luna names candidate moves in lists ("Qxd4 and f4 both lose"): link a bare push when it is one
    // of this position's own candidates and is not a location ("the pawn on f4").
    const roots = moveSources(brief.packet, human).filter(s => s.fenBefore === fen && /^[a-h][1-8](?:=[QRBN])?[+#]?$/.test(s.san));
    for (const m of text.matchAll(/(?<![\w-])[a-h][1-8](?:=[QRBN])?[+#]?(?![\w=+#-])/g)) {
      const start = m.index, end = start + m[0].length, source = roots.find(s => s.san === m[0]);
      if (!source || refs.some(r => r.start < end && start < r.end) || /\b(?:on|at|from|to|square|pawn|of)\s+$/i.test(text.slice(0, start))) continue;
      refs.push({ ...source, id: "", start, end });
    }
    return refs.sort((a, b) => a.start - b.start).map((r, i) => ({ ...r, id: `move-${i + 1}` }));
  }

  /** history empty: Luna's insight on the position. Otherwise it answers the player's last question. */
  async *talk(brief: LunaBrief, history: LunaTurn[], signal: AbortSignal): AsyncGenerator<LunaEvent> {
    const kind = history.length ? "reply" : "insight";
    if (this.runtime.state !== "ready") {
      yield { event: "status", data: { state: "loading_model", message: "Waking Luna…" } };
      await this.runtime.ensureReady(signal);
    }
    const f = brief.features;
    yield { event: "brief", data: { assessment: assessment(f.eval), best: f.lines[0]!.san, human: !!f.human, rating: f.rating, depth: f.depth } };
    const messages: ChatMessage[] = [...brief.messages, ...history.map(t => ({ role: t.role, content: t.content }))];
    // Luna was trained on single insights, so an open follow-up often comes back as an earlier answer
    // word for word. That is retried once, hotter; a reply that still repeats is flagged, not shown twice.
    const earlier = history.filter(t => t.role === "assistant").map(t => t.content);
    let best: { text: string; check: LunaCheck; repeat: boolean } | undefined, last: string[] = [];
    for (let attempt = 1; attempt <= 2; attempt++) {
      if (attempt > 1) yield { event: "retry", data: { attempt, reasons: last } };
      yield { event: "status", data: { state: "generating", message: attempt > 1 ? "Luna is taking another look…" : "Luna is thinking…" } };
      let text = "";
      for await (const delta of this.runtime.generate(messages, { maxTokens: this.options.maxTokens, temperature: attempt > 1 ? (kind === "reply" ? 0.8 : 0.6) : this.options.temperature }, signal)) {
        text += delta;
        yield { event: "token", data: { text: delta } };
      }
      text = text.trim();
      const check = checkReply(text, f, kind), repeat = earlier.some(e => repeats(e, text));
      const score = (x: { check: LunaCheck; repeat: boolean }) => x.check.reasons.length + (x.repeat ? 100 : 0);
      if (!best || score({ check, repeat }) < score(best)) best = { text, check, repeat };
      last = repeat ? ["repeats an earlier answer"] : check.reasons;
      // Insights retry on a failed check; replies only on a repeat (their check is advisory).
      if (!repeat && (check.ok || kind === "reply")) break;
    }
    const moveRefs = this.moveRefs(best!.text, brief);
    yield { event: "done", data: { kind, text: best!.text, moveRefs, check: best!.check, model: this.runtime.modelFile ?? "Luna", ...(best!.repeat ? { repeat: true } : {}) } };
  }
}
