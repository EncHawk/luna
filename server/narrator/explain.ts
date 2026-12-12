import type { VerificationContext } from "../facts/narration";
import type { Claim, EvidencePacket, ExplainRequest, NarrationEvent, NarrationMetrics, MoveRef, NarratorMode } from "../../shared/types";
import { allFacts, selectClaims } from "./claims";
import type { ModelRuntime } from "./client";
import { draftMessages, PROMPT_VERSION } from "./prompts";
import { verifyClaims } from "./verify";
import { checkSelection, codeSelection, renderCoachingPlan, scriptCopyRatio, selectionSchema, renderCode } from "./render";
export { renderTemplateNarration } from "./levels";
interface NarratorConfig {
    NARRATOR_MODE: NarratorMode;
    NARRATOR_MAX_TOKENS: number;
    NARRATOR_TEMPERATURE: number;
}
interface Result {
    moveRefs: MoveRef[];
    text: string;
    mode: NarratorMode;
    claims: Claim[];
    metrics: NarrationMetrics;
}
export function canonicalJson(value: unknown): string {
    if (Array.isArray(value))
        return `[${value.map(canonicalJson).join(",")}]`;
    if (value !== null && typeof value === "object")
        return `{${Object.entries(value).filter(([, v]) => v !== undefined).sort(([a], [b]) => a.localeCompare(b)).map(([k, v]) => `${JSON.stringify(k)}:${canonicalJson(v)}`).join(",")}}`;
    return JSON.stringify(value);
}
const importHeaders = { "Content-Type": "application/x-ndjson", "Content-Disposition": 'attachment; filename="narration-gaps.jsonl"' };
export class Narrator {
    private cache = new Map<string, Result>();
    constructor(public config: NarratorConfig, readonly runtime: ModelRuntime, readonly context: (packet: EvidencePacket) => VerificationContext, private readonly timeoutMs = 15000, private readonly gaps?: import("./gaps").GapLog) { }
    exportGaps() { return this.gaps?.export() ?? Promise.resolve(new Response("", { headers: importHeaders })); }
    private async recordGaps(packet: EvidencePacket, request: ExplainRequest, gaps: import("./render").CoachingGap[]) {
        for (const gap of gaps) try { await this.gaps?.record({ fen: packet.position.fen, ...((packet.playedMove?.move.uci ?? request.move ?? packet.lines[0]?.move.uci) ? {move: (packet.playedMove?.move.uci ?? request.move ?? packet.lines[0]?.move.uci)!} : {}), level: request.level, ...gap }); } catch { /* Logging must never prevent an explanation. */ }
    }
    setMode(mode: NarratorMode) { this.config = { ...this.config, NARRATOR_MODE: mode }; }
    async *explain(packet: EvidencePacket, request: ExplainRequest, signal: AbortSignal): AsyncGenerator<NarrationEvent> {
        signal.throwIfAborted();
        const started = performance.now(), context = this.context(packet);
        const claims = verifyClaims(selectClaims(packet, request), context), code = renderCode(context, request), { plan, rendered: baseline } = code;
        await this.recordGaps(packet, request, code.gaps);
        let selection = codeSelection(plan), mode: NarratorMode = "template", firstToken: number | null = null;
        const enabled = !code.fallback && this.config.NARRATOR_MODE !== "template", cold = enabled && this.runtime.state !== "ready" && this.runtime.state !== "template";
        if (enabled && this.runtime.state !== "ready" && this.runtime.state !== "template") {
            yield { event: "status", data: { state: "loading_model" } };
            try {
                await this.runtime.ensureReady(signal);
            }
            catch (error) {
                signal.throwIfAborted();
                yield { event: "status", data: { state: "template", message: String(error) } };
            }
        }
        if (enabled && this.runtime.state === "template")
            yield { event: "status", data: { state: "template", message: this.runtime.error ?? "Local selector unavailable; using code order." } };
        const key = new Bun.CryptoHasher("sha1").update(canonicalJson({ packet, request, model: enabled ? this.runtime.modelHash : "code", mode: this.config.NARRATOR_MODE, prompt: PROMPT_VERSION, maxTokens: this.config.NARRATOR_MAX_TOKENS, temperature: this.config.NARRATOR_TEMPERATURE })).digest("hex");
        yield { event: "evidence", data: { lines: packet.lines.length, facts: allFacts(packet).length, threats: packet.threats } };
        const cached = this.cache.get(key);
        yield { event: "claims", data: { claims: cached?.claims ?? claims } };
        if (cached) {
            yield { event: "move_refs", data: { moveRefs: cached.moveRefs } };
            yield { event: "token", data: { text: cached.text } };
            yield { event: "postcheck", data: { ok: true, flagged: [] } };
            yield { event: "done", data: { ...cached, cached: true } };
            return;
        }
        const metrics: NarrationMetrics = { selected: plan.facts.length, verified: plan.facts.length, attempts: 0, rawFlagged: false, coverage: true, firstTokenMs: null, elapsedMs: 0, completionTokens: 0, tokensPerSecond: null, peakMemoryBytes: null, loadMs: 0, healthy: !enabled || this.runtime.state === "ready" };
        if (enabled && this.runtime.state === "ready" && plan.facts.some(f => !f.required)) {
            const controller = new AbortController(), timer = setTimeout(() => controller.abort(new Error("Fact selection timed out")), this.timeoutMs);
            metrics.attempts = 1;
            let draft = "";
            try {
                for await (const delta of this.runtime.generate(draftMessages(packet, claims, request, context), { maxTokens: Math.min(256, this.config.NARRATOR_MAX_TOKENS), temperature: this.config.NARRATOR_TEMPERATURE, jsonSchema: selectionSchema(plan), onUsage: n => { metrics.completionTokens = n; } }, AbortSignal.any([signal, controller.signal]))) {
                    if (firstToken === null)
                        firstToken = performance.now() - started;
                    draft += delta;
                }
                const checked = checkSelection(draft, plan);
                metrics.selectionValid = checked.ok;
                if (checked.ok) {
                    selection = checked.selection!;
                    mode = "model";
                }
                else {
                    metrics.rawFlagged = true;
                    metrics.selectionError = checked.flagged.join("; ");
                }
            }
            catch (error) {
                signal.throwIfAborted();
                metrics.selectionValid = false;
                metrics.rawFlagged = true;
                metrics.selectionError = String(error);
            }
            finally {
                clearTimeout(timer);
                controller.abort();
            }
            if (mode === "template")
                yield { event: "status", data: { state: "template", message: "Optional fact selection failed validation; using code order." } };
        }
        let rendered = baseline;
        if (mode === "model") try { rendered = renderCoachingPlan(plan, selection); } catch { mode = "template"; await this.recordGaps(packet, request, [{reason:"selected_render_failure"}]); }
        if (metrics.selectionError) await this.recordGaps(packet, request, [{reason:"selection_failure"}]);
        const { text, moveRefs } = rendered;
        metrics.selectedFactIds = rendered.factIds;
        metrics.scriptCopyRatio = scriptCopyRatio(text, baseline.text);
        metrics.firstTokenMs = firstToken;
        metrics.elapsedMs = performance.now() - started;
        metrics.peakMemoryBytes = enabled ? this.runtime.peakMemoryBytes : null;
        metrics.loadMs = cold ? this.runtime.loadMs : 0;
        if (enabled && this.runtime.promptTokens !== undefined)
            metrics.promptTokens = this.runtime.promptTokens;
        metrics.tokensPerSecond = metrics.completionTokens && firstToken !== null ? metrics.completionTokens / Math.max(.001, (metrics.elapsedMs - firstToken) / 1000) : null;
        const result: Result = { text, moveRefs, mode, claims, metrics };
        if (!enabled || mode === "model" || this.runtime.state === "template") {
            this.cache.set(key, result);
            if (this.cache.size > 256)
                this.cache.delete(this.cache.keys().next().value!);
        }
        yield { event: "move_refs", data: { moveRefs } };
        for (let offset = 0; offset < text.length; offset += 120) {
            signal.throwIfAborted();
            yield { event: "token", data: { text: text.slice(offset, offset + 120) } };
        }
        yield { event: "postcheck", data: { ok: true, flagged: [] } };
        yield { event: "done", data: { mode, text, moveRefs, cached: false, metrics } };
    }
}
