import type { VerificationContext } from "../facts/narration";
import type { Claim, EvidencePacket, ExplainRequest, NarrationEvent, NarrationMetrics, MoveRef, NarratorMode } from "../../shared/types";
import { buildMoveRefs } from "./move-refs";
import { allFacts, selectClaims } from "./claims";
import type { ModelRuntime } from "./client";
import { claimSentence, levels, renderTemplateNarration, withinLimit, wordCount } from "./levels";
import { prefix, PROMPT_VERSION, renderBrief } from "./prompts";
import { postCheck, verifyClaims } from "./verify";
export { renderTemplateNarration, renderHybridNarration } from "./levels";

interface NarratorConfig { NARRATOR_MODE: NarratorMode; NARRATOR_MAX_TOKENS: number; NARRATOR_TEMPERATURE: number }
interface Result { moveRefs: MoveRef[]; text: string; mode: NarratorMode; claims: Claim[]; metrics: NarrationMetrics }
export function canonicalJson(value: unknown): string {
  if (Array.isArray(value)) return `[${value.map(canonicalJson).join(",")}]`;
  if (value !== null && typeof value === "object") return `{${Object.entries(value).filter(([, v]) => v !== undefined).sort(([a], [b]) => a.localeCompare(b)).map(([k, v]) => `${JSON.stringify(k)}:${canonicalJson(v)}`).join(",")}}`;
  return JSON.stringify(value);
}
export class Narrator {
  private cache = new Map<string, Result>();
  constructor(public config: NarratorConfig, readonly runtime: ModelRuntime, readonly context: (packet: EvidencePacket) => VerificationContext, private readonly timeoutMs = 45000) {}
  setMode(mode: NarratorMode) { this.config = { ...this.config, NARRATOR_MODE: mode }; }
  async *explain(packet: EvidencePacket, request: ExplainRequest, signal: AbortSignal): AsyncGenerator<NarrationEvent> {
    signal.throwIfAborted();
    const started = performance.now();
    const cold = this.config.NARRATOR_MODE !== "template" && this.runtime.state !== "ready" && this.runtime.state !== "template";
    const claims = verifyClaims(selectClaims(packet, request), this.context(packet));
    const verified = claims.filter(c => c.status === "verified");
    for (const c of claims.filter(c => c.status === "dropped")) console.warn(JSON.stringify({ message: "Narration claim dropped", id: c.id, type: c.type, reason: c.reason }));
    let loadError: string | undefined;
    if (this.config.NARRATOR_MODE !== "template" && this.runtime.state !== "ready" && this.runtime.state !== "template") {
      yield { event: "status", data: { state: "loading_model" } };
      try { await this.runtime.ensureReady(signal); }
      catch (error) { signal.throwIfAborted(); loadError = error instanceof Error ? error.message : "Model unavailable; using template mode"; }
    }
    if (this.config.NARRATOR_MODE !== "template" && (loadError || this.runtime.state === "template")) {
      yield { event: "status", data: { state: "template", message: loadError ?? this.runtime.error ?? "Local model unavailable. Check Settings and restart the app to retry; using template mode." } };
    }
    const key = new Bun.CryptoHasher("sha1").update(canonicalJson({ packet, level: request.level, type: request.type, moves: request.moves, question: request.question, model: this.runtime.modelHash, mode: this.config.NARRATOR_MODE, prompt: PROMPT_VERSION, maxTokens: this.config.NARRATOR_MAX_TOKENS, temperature: this.config.NARRATOR_TEMPERATURE })).digest("hex");
    yield { event: "evidence", data: { lines: packet.lines.length, facts: allFacts(packet).length, threats: packet.threats } };
    const cached = this.cache.get(key);
    yield { event: "claims", data: { claims: cached?.claims ?? claims } };
    if (cached) {
      yield { event: "move_refs", data: { moveRefs: cached.moveRefs } };
      yield { event: "token", data: { text: cached.text } }; yield { event: "postcheck", data: { ok: true, flagged: [] } };
      yield { event: "done", data: { mode: cached.mode, text: cached.text, moveRefs: cached.moveRefs, metrics: cached.metrics, cached: true } }; return;
    }
    let fallbackReason = "";
    let mode: NarratorMode = "template", text = "", firstToken: number | null = null;
    const metrics: NarrationMetrics = { selected: claims.length, verified: verified.length, attempts: 0, rawFlagged: false, coverage: false, firstTokenMs: null, elapsedMs: 0, completionTokens: 0, tokensPerSecond: null, peakMemoryBytes: null, loadMs: cold ? this.runtime.loadMs : 0, healthy: this.runtime.state === "ready" };
    const generate = async (hybrid: boolean): Promise<string | null> => {
      let flagged: string[] = [], errors = 0;
      for (let attempt = 0; attempt < 3; attempt++) {
        signal.throwIfAborted(); metrics.attempts++;
        let draft = "";
        const controller = new AbortController(), timer = setTimeout(() => controller.abort(new Error("Generation exceeded 45 seconds")), this.timeoutMs);
        const localSignal = AbortSignal.any([signal, controller.signal]);
        try {
          let usage = 0;
          const messages = [...prefix(request.level), { role: "user" as const, content: hybrid
            ? "Write only a general lead-in and one takeaway, 40 words total. No chess facts, evaluations, moves, squares, tactics or outcomes. Suggest comparing the verified ideas before choosing a move."
            : renderBrief(packet, verified, request.level, request) + (flagged.length ? `\nRemove these unsupported phrases and shorten if required:\n${flagged.join("\n")}` : "") }];
          for await (const delta of this.runtime.generate(messages, { maxTokens: hybrid ? Math.min(80, this.config.NARRATOR_MAX_TOKENS) : this.config.NARRATOR_MAX_TOKENS, temperature: this.config.NARRATOR_TEMPERATURE / (attempt + 1), onUsage: n => { usage = n; } }, localSignal)) {
            if (firstToken === null) firstToken = performance.now() - started;
            draft += delta;
          }
          metrics.completionTokens += usage;
          const check = postCheck(draft, packet, hybrid ? [] : verified);
          const limit = hybrid ? 40 : levels[request.level].words;
          const forbiddenHybrid = hybrid && /\b(?:[a-h][1-8]|pawn|knight|bishop|rook|queen|king|mate|pin|fork|wins?|loses?|winning|losing|advantage|equal|better|best)\b|\d+\s*[%+]/i.test(draft);
          const script = renderTemplateNarration(packet, request.level, verified, request);
          const required = request.type === "why_mistake" || request.type === "why_good" || request.type === "human_vs_engine"
            ? script.split(/(?<=[.!?])\s+/).filter(s => /^(?:You played|The immediate idea|The idea|You bring|Look at the reply|Then:|Instead, try)/.test(s))
            : [];
          let cursor = 0;
          const ordered = required.every(sentence => { const index = draft.indexOf(sentence, cursor); if (index < 0) return false; cursor = index + sentence.length; return true; });
          flagged = [...check.flagged, ...(!hybrid && !ordered ? ["Keep the played move, verified purpose, reply sequence and better move in order"] : []), ...(wordCount(draft) > limit ? ["Word limit exceeded"] : []), ...(forbiddenHybrid ? ["Hybrid wrapper must not contain chess assertions"] : []), ...(!draft.trim() ? ["Empty model response"] : [])];
          if (!hybrid || this.config.NARRATOR_MODE === "hybrid") metrics.rawFlagged = flagged.length > 0;
          if (!flagged.length) return draft.trim();
          fallbackReason = "Model prose did not pass evidence or length checks. Try another installed model in Settings or retry the explanation.";
        } catch (error) {
          signal.throwIfAborted(); errors++;
          fallbackReason = `Local model request failed: ${error instanceof Error ? error.message : String(error)}. Check the local runtime in Settings and retry.`;
          if (errors >= 2) return null;
        } finally { clearTimeout(timer); controller.abort(); }
      }
      return null;
    };
    if (this.config.NARRATOR_MODE !== "template" && this.runtime.state === "ready") {
      if (this.config.NARRATOR_MODE === "model") { text = await generate(false) ?? ""; if (text) mode = "model"; }
      if (!text) {
        const wrapper = await generate(true);
        if (wrapper) { text = withinLimit(`${renderTemplateNarration(packet, request.level, verified, request)} ${wrapper}`, request.level); mode = "hybrid"; }
      }
    }
    if (mode !== this.config.NARRATOR_MODE && fallbackReason) yield { event: "status", data: { state: mode, message: `${fallbackReason} Using ${mode} narration.` } };
    if (!text) text = renderTemplateNarration(packet, request.level, verified, request);
    // A final check covers template assembly too. Nothing unverified is streamed.
    const finalCheck = postCheck(text, packet, verified);
    if (!finalCheck.ok) {
      text = text.split(/(?<=[.!?])\s+/).filter(s => !finalCheck.flagged.includes(s)).join(" ");
      if (!text) text = "No verified explanation is available. Takeaway: inspect the legal moves.";
      mode = "template";
    }
    text = withinLimit(text, request.level);
    const top = new Set(allFacts(packet).slice(0, 2).map(f => f.id));
    metrics.coverage = verified.some(c => c.factId && top.has(c.factId) && text.includes(claimSentence(c, request.level)));
    metrics.firstTokenMs = firstToken; metrics.elapsedMs = performance.now() - started;
    metrics.peakMemoryBytes = this.runtime.peakMemoryBytes;
    metrics.tokensPerSecond = metrics.completionTokens && firstToken !== null ? metrics.completionTokens / Math.max(0.001, (metrics.elapsedMs - firstToken) / 1000) : null;
    // Linking is a final trust boundary too: never release an unlinked move mention.
    const links = buildMoveRefs(text, packet);
    if (links.unsupported.length) {
      text = text.split(/(?<=[.!?])\s+/).filter(s => !buildMoveRefs(s, packet).unsupported.length).join(" ") || "No verified continuation is available.";
      mode = "template";
    }
    const { moveRefs } = buildMoveRefs(text, packet);
    const result: Result = { text, mode, claims, metrics, moveRefs };
    // Do not preserve a transient generation failure as a healthy-model cache hit.
    if (mode === this.config.NARRATOR_MODE || this.runtime.state === "template") {
      this.cache.set(key, result); if (this.cache.size > 256) this.cache.delete(this.cache.keys().next().value!);
    }
    yield { event: "move_refs", data: { moveRefs } };
    for (let offset = 0; offset < text.length; offset += 120) { signal.throwIfAborted(); yield { event: "token", data: { text: text.slice(offset, offset + 120) } }; }
    yield { event: "postcheck", data: postCheck(text, packet, verified) };
    yield { event: "done", data: { mode, text, moveRefs, cached: false, metrics } };
  }
}
