import { createHash } from "node:crypto";
import type { ChatMessage } from "../../../server/narrator/client";
import { prompt, PROMPT_VERSIONS } from "../../../server/insights/prompts";
import { analysisResult, ANALYSE_TOOL, MOVE_RULE, movesFrom, renderChatPrompt, turnOf, type AnalyseResult } from "../../../server/insights/tools";
import { Position } from "../../../server/chess/position";
export { ANALYSE_TOOL };
import { type InsightFeatures, type InsightLine, type Side } from "../../../server/insights/features";
import type { InsightExample } from "../generate";

/**
 * Luna's benchmark cases, built deterministically from the held-out test split. The same dataset
 * and BENCH_VERSION always give the same cases, so two models' reports compare case by case.
 * Changing a prompt or question below changes what is measured: bump BENCH_VERSION when you do.
 */
// v2: followup and tools run in the chat prompt (prompts/coach-chat) with the app's analyse tool and result format.
// v3: Lichess move numbers and a `turn` field everywhere, in place of paired lines.
export const BENCH_VERSION = "luna-bench.v3";
export type Suite = "insight" | "lines" | "followup" | "tools";
export const SUITES: Suite[] = ["insight", "lines", "followup", "tools"];
/** Writing the panel insight is Luna's main job; the other three measure reading and conversation. */
export const WEIGHTS: Record<Suite, number> = { insight: 40, lines: 20, followup: 20, tools: 20 };
export const SIZES = { full: { insight: 45, lines: 60, followup: 30, tools: 24 }, quick: { insight: 15, lines: 24, followup: 12, tools: 9 } } as const;

export interface Case {
  suite: Suite; id: string; rowId: string; phase: string; kind: string;
  messages: ChatMessage[];
  /** Moves (or for side questions "White"/"Black") a correct answer must give. */
  want: string[];
  features: InsightFeatures;
  /** followup/tools: the answer the conversation already contains (for the repetition check). */
  prior?: string;
  /** tools: the move whose continuation Luna must ask the engine for. */
  ask?: string;
}

export const strip = (san: string) => san.replace(/[+#!?]+$/, "");
export const sideName = (s: Side) => s === "w" ? "White" : "Black";
const other = (s: Side): Side => s === "w" ? "b" : "w";
const rank = (salt: string, id: string) => createHash("sha1").update(`${BENCH_VERSION}:${salt}:${id}`).digest("hex");
const order = (rows: InsightExample[], salt: string) => [...rows].sort((a, b) => rank(salt, a.id).localeCompare(rank(salt, b.id)));
const coin = (salt: string, id: string, n: number) => parseInt(rank(salt, id).slice(0, 8), 16) % n;
/** Side that plays ply i of a line starting with `turn` to move. */
const sideAt = (turn: Side, i: number): Side => i % 2 === 0 ? turn : other(turn);
const unique = (line: string[], i: number) => line.filter(s => strip(s) === strip(line[i]!)).length === 1;

export const LINES_SYSTEM = prompt("bench-lines", { move_rule: MOVE_RULE });

/** Insight: the exact trained prompt, scored by the dataset checker. Stratified by phase. */
function insightCases(rows: InsightExample[], n: number): Case[] {
  const phases = ["opening", "middlegame", "endgame"], per = Math.ceil(n / phases.length);
  return phases.flatMap(phase => order(rows.filter(r => r.phase === phase), "insight").slice(0, per)).slice(0, n).map(r => ({
    suite: "insight", id: `insight:${r.id}`, rowId: r.id, phase: r.phase, kind: "insight",
    messages: r.messages.slice(0, 2), want: [strip(r.features.lines[0]!.san)], features: r.features,
  }));
}

/** Lines: can Luna read whose move is whose in a paired engine line? Exact answers. */
function lineCases(rows: InsightExample[], n: number): Case[] {
  const out: Case[] = [];
  for (const r of order(rows.filter(r => r.features.lines[0]!.pvSan.length >= 6), "lines")) {
    if (out.length >= n) break;
    const f = r.features, line = f.lines[0]!.pvSan.slice(0, 8), turn = f.turn;
    const user = (q: string) => `Position (FEN): ${f.fen}\nturn: ${turnOf(f.fen)}\nEngine line: ${movesFrom(f.fen, line)}\n${q}`;
    const add = (kind: string, q: string, want: string[]) => out.length < n && out.push({ suite: "lines", id: `lines:${r.id}:${kind}`, rowId: r.id, phase: r.phase, kind,
      messages: [{ role: "system", content: LINES_SYSTEM }, { role: "user", content: user(q) }], want, features: f });
    const side: Side = coin("list", r.id, 2) ? "w" : "b";
    add(`list-${sideName(side).toLowerCase()}`, `List only ${sideName(side)}'s moves in this line.`, line.filter((_, i) => sideAt(turn, i) === side).map(strip));
    const solo = line.map((_, i) => i).filter(i => unique(line, i));
    if (solo.length) { const i = solo[coin("side", r.id, solo.length)]!; add("whose", `Which side plays ${line[i]}? Answer White or Black.`, [sideName(sideAt(turn, i))]); }
    const next = solo.filter(i => i + 1 < line.length);
    if (next.length) { const i = next[coin("next", r.id, next.length)]!; add("next", `What does ${sideName(sideAt(turn, i + 1))} play right after ${sideName(sideAt(turn, i))} plays ${line[i]}?`, [strip(line[i + 1]!)]); }
  }
  return out;
}

/** Follow-up: a question after Luna's insight, answerable from the brief alone. */
function followupCases(rows: InsightExample[], n: number): Case[] {
  const out: Case[] = [];
  for (const r of order(rows, "followup")) {
    if (out.length >= n) break;
    const f = r.features, best = f.lines[0]!, prior = r.messages[2]!.content, mover = sideName(f.turn), opp = sideName(other(f.turn));
    const kinds: { kind: string; q: string; want: string[] }[] = [];
    if (best.pvSan.length >= 2) kinds.push({ kind: "reply", q: `What is ${opp}'s best reply to ${best.san}?`, want: [strip(best.pvSan[1]!)] });
    const alt = f.lines[1];
    if (alt) kinds.push({ kind: "compare", q: coin("cmp", r.id, 2) ? `Which is better for ${mover} here, ${alt.san} or ${best.san}?` : `Which is better for ${mover} here, ${best.san} or ${alt.san}?`, want: [strip(best.san)] });
    if (f.threat) kinds.push({ kind: "threat", q: `What is ${sideName(f.threat.side)} threatening?`, want: [strip(f.threat.san)] });
    if (!kinds.length) continue;
    const k = kinds[coin("kind", r.id, kinds.length)]!;
    out.push({ suite: "followup", id: `followup:${r.id}:${k.kind}`, rowId: r.id, phase: r.phase, kind: k.kind, want: k.want, features: f, prior,
      messages: [renderChatPrompt(f), { role: "assistant", content: prior }, { role: "user", content: k.q }] });
  }
  return out;
}

/** Tools: a what-if about an alternative whose continuation is not in the brief, so Luna must ask. */
function toolCases(rows: InsightExample[], n: number): Case[] {
  const out: Case[] = [];
  for (const r of order(rows, "tools")) {
    if (out.length >= n) break;
    const f = r.features, alts = f.lines.slice(1).filter(l => l.pvSan.length >= 2);
    if (!alts.length) continue;
    const alt = alts[coin("alt", r.id, alts.length)]!, prior = r.messages[2]!.content;
    out.push({ suite: "tools", id: `tools:${r.id}`, rowId: r.id, phase: r.phase, kind: "what-if", want: [strip(alt.pvSan[1]!)], ask: strip(alt.san), features: f, prior,
      messages: [renderChatPrompt(f), { role: "assistant", content: prior },
        { role: "user", content: `What happens if ${sideName(f.turn)} plays ${alt.san} instead?` }] });
  }
  return out;
}

/**
 * The frozen "engine" behind the analyse tool: the depth-18 lines already in the brief's features.
 * Any request that follows a known line gets its continuation; anything else gets a clear refusal.
 */
export function analyseFromFeatures(f: InsightFeatures, moves: unknown): AnalyseResult | { error: string } {
  const asked = Array.isArray(moves) ? moves.map(m => strip(String(m).trim())) : [];
  if (!asked.length) return { error: "Name at least one move to play from the current position." };
  const known: InsightLine[] = f.lines;
  const line = known.find(l => asked.length < l.pvSan.length && asked.every((m, i) => strip(l.pvSan[i]!) === m));
  if (!line) return { error: `No engine data for ${asked.join(" ")} in this benchmark. Ask about one of the candidate moves from the current position.` };
  const turn = asked.length % 2 ? other(f.turn) : f.turn;
  let reached = Position.fromStrictFen(f.fen);
  for (const uci of line.pvUci.slice(0, asked.length)) reached = reached.play(uci);
  return analysisResult(f.fen, line.pvSan.slice(0, asked.length), { fen: reached.fen(), eval: line, lines: [{ ...line, pvSan: line.pvSan.slice(asked.length) }] });
}

export function buildCases(rows: InsightExample[], sizes: Record<Suite, number>, suites: Suite[] = SUITES): Case[] {
  const make: Record<Suite, (rows: InsightExample[], n: number) => Case[]> = { insight: insightCases, lines: lineCases, followup: followupCases, tools: toolCases };
  return suites.flatMap(s => make[s](rows, sizes[s]));
}

/** Two reports compare only when they ran the very same cases with the same prompts. */
export function caseSetHash(cases: Case[]): string {
  return createHash("sha1").update(BENCH_VERSION).update(JSON.stringify(PROMPT_VERSIONS)).update(LINES_SYSTEM).update(cases.map(c => `${c.id}\n${JSON.stringify(c.messages)}\n${c.want.join(" ")}`).join("\n")).digest("hex").slice(0, 16);
}
