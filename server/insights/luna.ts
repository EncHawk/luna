import type { ChatMessage, ModelRuntime, ToolChat, ToolChatMessage } from "../narrator/client";
import { buildMoveRefs, moveSources } from "../facts/move-refs";
import type { EvidencePacket, HumanLike, MoveRef } from "../../shared/types";
import type { LunaCheck, LunaEvent, LunaTurn } from "../../shared/luna";
import { checkInsight } from "./check";
import { assessment, featuresFromPacket, numbered, renderInsightPrompt, type InsightFeatures, type InsightLine } from "./features";
import { questionMoves } from "./questions";
import { dropRatingTalk } from "./rating";
import { analysisResult, ANALYSE_TOOL, movesFrom, playRequest, reachedLines, renderChatPrompt, type ToolReach } from "./tools";

/** One position's evidence, kept so follow-up questions never rerun the engines. */
export interface LunaBrief { packet: EvidencePacket; human: HumanLike | null; features: InsightFeatures; messages: ChatMessage[] }
interface Options { maxTokens: number; temperature: number }
/** How the chat reaches other positions: the handler's engine + Maia brief for any position. */
export interface LunaTools { briefAt(fen: string, lastMove: { fenBefore: string; uci: string }): Promise<LunaBrief> }
const canChat = (runtime: ModelRuntime): runtime is ModelRuntime & ToolChat => typeof (runtime as Partial<ToolChat>).chat === "function";
const MAX_TOOL_ROUNDS = 3;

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

  moveRefs(text: string, brief: LunaBrief, extra: InsightLine[] = []): MoveRef[] {
    const fen = brief.packet.position.fen;
    const human = [...(brief.human?.moves ?? []).map(m => ({ fen, line: [m.uci], role: "better" as const })),
      ...extra.filter(l => l.pvUci.length).map(l => ({ fen: l.fen ?? fen, line: l.pvUci, role: "better" as const }))];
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

  /**
   * history empty: Luna's insight on the position, from the trained prompt. Otherwise it answers the
   * player's last question; with `tools` it does so in the chat prompt and asks the engine for lines.
   */
  async *talk(brief: LunaBrief, history: LunaTurn[], signal: AbortSignal, tools?: LunaTools): AsyncGenerator<LunaEvent> {
    const kind = history.length ? "reply" : "insight";
    if (this.runtime.state !== "ready") {
      yield { event: "status", data: { state: "loading_model", message: "Waking Luna…" } };
      await this.runtime.ensureReady(signal);
    }
    const f = brief.features;
    yield { event: "brief", data: { assessment: assessment(f.eval), best: f.lines[0]!.san, human: !!f.human, rating: f.rating, depth: f.depth } };
    if (kind === "reply" && tools && canChat(this.runtime)) { yield* this.chatReply(this.runtime, brief, history, signal, tools); return; }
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
      // Rating talk ("at this rating") is a trained habit, removed before the check and the move links.
      text = dropRatingTalk(text.trim());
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

  /**
   * A follow-up in the chat prompt (prompts/coach-chat). Luna never calculates: moves named in the
   * question are analysed before Luna answers, and Luna can ask the engine about more lines itself.
   * Every line a tool returned becomes checkable and hoverable, just like the brief's own lines.
   */
  private async *chatReply(runtime: ModelRuntime & ToolChat, brief: LunaBrief, history: LunaTurn[], signal: AbortSignal, tools: LunaTools): AsyncGenerator<LunaEvent> {
    const f = brief.features, reaches: ToolReach[] = [], notLegal: string[] = [];
    const messages: ToolChatMessage[] = [renderChatPrompt(f), ...history.map(t => ({ role: t.role, content: t.content }))];
    const analyse = async (moves: unknown) => {
      const request = playRequest(f.fen, moves), last = request.played.at(-1);
      let reached = brief;
      if (last) {
        try { reached = await tools.briefAt(request.fen, { fenBefore: last.fenBefore, uci: last.uci }); }
        catch (error) { signal.throwIfAborted(); return { result: { turn: null, played: movesFrom(f.fen, request.played.map(m => m.san)), gameOver: error instanceof Error ? error.message : "The game is over." }, request }; }
      }
      const r = reached.features;
      reaches.push({ played: request.played.map(({ san, uci }) => ({ san, uci })), features: r });
      const notes = [...r.facts.slice(0, 5).map(x => x.text), ...(r.threat ? [`If it were their move, ${r.threat.side === "w" ? "White" : "Black"} would play ${movesFrom(r.threat.fen, r.threat.pvSan)}`] : [])];
      return { result: analysisResult(f.fen, request.played.map(m => m.san), { fen: r.fen, eval: r.eval, lines: r.lines, notes }, request.notLegal), request };
    };
    const call = async function* (moves: unknown): AsyncGenerator<LunaEvent, string> {
      const label = Array.isArray(moves) ? moves.map(String).join(" ") : "";
      yield { event: "status", data: { state: "tool", message: `Checking ${label || "the position"}…` } };
      const { result, request } = await analyse(moves);
      if (request.notLegal) notLegal.push(request.notLegal.move);
      yield { event: "tool", data: { label: request.played.length ? numbered(request.played.map(m => m.san), f.turn, f.fullmove) : "", ...(request.notLegal ? { notLegal: request.notLegal } : {}) } };
      return JSON.stringify(result);
    };
    // Moves the player named are always analysed, whether or not Luna would have asked.
    const question = history.at(-1)?.role === "user" ? history.at(-1)!.content : "", named = questionMoves(question);
    if (named.length && (named[0]!.length > 2 || playRequest(f.fen, [named[0]]).played.length)) {
      const content = yield* call(named);
      messages.push({ role: "assistant", content: "", tool_calls: [{ function: { name: "analyse", arguments: { moves: named } } }] }, { role: "tool", tool_name: "analyse", content });
    }
    const earlier = history.filter(t => t.role === "assistant").map(t => t.content);
    let text = "";
    yield { event: "status", data: { state: "generating", message: "Luna is thinking…" } };
    for (let round = 0; round <= MAX_TOOL_ROUNDS && !text; round++) {
      const last = round === MAX_TOOL_ROUNDS;
      const reply = await runtime.chat(messages, { maxTokens: this.options.maxTokens, temperature: this.options.temperature, ...(last ? {} : { tools: [ANALYSE_TOOL] }) }, signal);
      if (!reply.toolCalls.length || last) { text = dropRatingTalk(reply.content.trim()); break; }
      messages.push({ role: "assistant", content: reply.content, tool_calls: reply.toolCalls.map(c => ({ function: { name: c.name, arguments: c.arguments } })) });
      for (const c of reply.toolCalls) {
        const content = c.name === "analyse" ? yield* call(c.arguments.moves) : JSON.stringify({ error: `Unknown tool ${c.name}` });
        messages.push({ role: "tool", tool_name: c.name, content });
      }
      yield { event: "status", data: { state: "generating", message: "Luna is thinking…" } };
    }
    let repeat = earlier.some(e => repeats(e, text));
    if (repeat || !text) {
      yield { event: "retry", data: { attempt: 2, reasons: [text ? "repeats an earlier answer" : "empty answer"] } };
      const again = dropRatingTalk((await runtime.chat(messages, { maxTokens: this.options.maxTokens, temperature: 0.8 }, signal)).content.trim());
      if (again && !earlier.some(e => repeats(e, again))) { text = again; repeat = false; }
      else if (!text) text = again;
    }
    const extra = reachedLines(f.fen, reaches);
    // A move the tool reported as illegal may be named: saying it cannot be played is the point.
    const illegal = new Set(notLegal.map(m => m.replace(/[+#!?]+$/, "")));
    const checkText = (answer: string): LunaCheck => {
      const reasons = checkReply(answer, { ...f, lines: [...f.lines, ...extra] }, "reply").reasons
        .filter(r => !illegal.has(/^move (\S+) is not in the lines/.exec(r)?.[1]?.replace(/[+#!?]+$/, "") ?? "\0"));
      return { ok: reasons.length === 0, reasons };
    };
    let check = checkText(text);
    // An answer with moves or claims the engine does not back gets up to two more tries; the cleanest one is shown.
    for (let attempt = 2; attempt <= 3 && text && !repeat && !check.ok; attempt++) {
      yield { event: "retry", data: { attempt, reasons: check.reasons } };
      yield { event: "status", data: { state: "generating", message: "Luna is taking another look…" } };
      const again = dropRatingTalk((await runtime.chat(messages, { maxTokens: this.options.maxTokens, temperature: attempt === 2 ? 0.6 : 0.8 }, signal)).content.trim()), second = checkText(again);
      if (again && second.reasons.length < check.reasons.length && !earlier.some(e => repeats(e, again))) { text = again; check = second; }
    }
    for (let i = 0; i < text.length; i += 24) yield { event: "token", data: { text: text.slice(i, i + 24) } };
    yield { event: "done", data: { kind: "reply", text, moveRefs: this.moveRefs(text, brief, extra), check, model: this.runtime.modelFile ?? "Luna", ...(repeat ? { repeat: true } : {}) } };
  }
}
