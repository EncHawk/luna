import { checkReply, repeats } from "../../../server/insights/luna";
import { strip, WEIGHTS, type Case, type Suite } from "./cases";

/** What one model did on one case: its final text, the tool calls it made, and its latency. */
export interface Outcome { text: string; calls: { moves: unknown }[]; elapsedMs: number; error?: string }
export interface Result { id: string; suite: Suite; kind: string; phase: string; pass: boolean; checks: Record<string, boolean>; reasons: string[]; text: string; elapsedMs: number }

const SAN = /(?<![\w])(?:O-O-O|O-O|[KQRBN][a-h]?[1-8]?x?[a-h][1-8]|[a-h]x[a-h][1-8](?:=[QRBN])?|[a-h][1-8](?:=[QRBN])?)[+#]?(?![\w-])/g;
const sans = (text: string) => [...text.matchAll(SAN)].map(m => strip(m[0]));
const mentions = (text: string, move: string) => sans(text).includes(strip(move));

/** Lines answers are exact: the moves in order, the one move asked for, or the side. */
export function scoreLines(text: string, want: string[]): boolean {
  if (want.length === 1 && /^(?:White|Black)$/.test(want[0]!)) {
    const w = /\bwhite\b/i.test(text), b = /\bblack\b/i.test(text);
    return want[0] === "White" ? w && !b : b && !w;
  }
  const got = sans(text.replace(/\b\d+\.+\s*/g, " ").replace(/\.\./g, " "));
  return want.length === 1 ? got[0] === want[0] : JSON.stringify(got) === JSON.stringify(want);
}

export function score(c: Case, o: Outcome): Result {
  const text = o.text.trim(), base = { id: c.id, suite: c.suite, kind: c.kind, phase: c.phase, text, elapsedMs: o.elapsedMs };
  if (o.error) return { ...base, pass: false, checks: { ran: false }, reasons: [o.error] };
  if (c.suite === "lines") { const ok = scoreLines(text, c.want); return { ...base, pass: ok, checks: { exact: ok }, reasons: ok ? [] : [`want ${c.want.join(" ")}`] }; }
  if (c.suite === "insight") {
    const check = checkReply(text, c.features, "insight");
    return { ...base, pass: check.ok, checks: { checker: check.ok, namesBest: mentions(text, c.want[0]!) }, reasons: check.reasons };
  }
  // followup and tools: answer the question, pass the checker, and do not repeat the insight.
  const check = checkReply(text, c.features, "reply"), answered = c.want.some(m => mentions(text, m)), fresh = !repeats(c.prior ?? "", text);
  const checks: Record<string, boolean> = { answered, checker: check.ok, notRepeated: fresh }, first = o.calls[0]?.moves;
  if (c.suite === "tools") {
    checks.calledTool = o.calls.length > 0;
    checks.rightMove = Array.isArray(first) && strip(String(first[0] ?? "")) === c.ask;
  }
  const reasons = [...(answered ? [] : [`does not give ${c.want.join(" or ")}`]), ...(fresh ? [] : ["repeats the earlier answer"]), ...check.reasons,
    ...(checks.calledTool === false ? ["never called analyse"] : []), ...(checks.calledTool && !checks.rightMove ? [`analysed ${JSON.stringify(first)} instead of ${c.ask}`] : [])];
  return { ...base, pass: Object.values(checks).every(Boolean), checks, reasons };
}

const pct = (n: number, d: number) => d ? Math.round(n / d * 1000) / 10 : 0;
const quantile = (xs: number[], q: number) => { const s = [...xs].sort((a, b) => a - b); return s.length ? s[Math.min(s.length - 1, Math.floor(s.length * q))]! : null; };

/** Per-suite score (percent of cases passed), sub-check rates, and the weighted overall score. */
export function summarize(results: Result[]) {
  const suites: Record<string, { score: number; n: number; checks: Record<string, number>; byKind: Record<string, number>; byPhase: Record<string, number>; latencyMs: { p50: number | null; p90: number | null } }> = {};
  for (const suite of [...new Set(results.map(r => r.suite))]) {
    const rs = results.filter(r => r.suite === suite), rate = (sub: Result[]) => pct(sub.filter(r => r.pass).length, sub.length);
    const checks = [...new Set(rs.flatMap(r => Object.keys(r.checks)))];
    suites[suite] = {
      score: rate(rs), n: rs.length,
      checks: Object.fromEntries(checks.map(k => [k, pct(rs.filter(r => r.checks[k]).length, rs.length)])),
      byKind: Object.fromEntries([...new Set(rs.map(r => r.kind))].map(k => [k, rate(rs.filter(r => r.kind === k))])),
      byPhase: Object.fromEntries([...new Set(rs.map(r => r.phase))].map(p => [p, rate(rs.filter(r => r.phase === p))])),
      latencyMs: { p50: quantile(rs.map(r => r.elapsedMs), .5), p90: quantile(rs.map(r => r.elapsedMs), .9) },
    };
  }
  const weight = Object.keys(suites).reduce((sum, s) => sum + WEIGHTS[s as Suite], 0);
  const overall = Math.round(Object.entries(suites).reduce((sum, [s, v]) => sum + v.score * WEIGHTS[s as Suite], 0) / Math.max(1, weight) * 10) / 10;
  return { overall, suites };
}

/**
 * Did the new model's training work? Paired, case by case, against a baseline report from the same
 * case set. Improved: overall up by 2+ points and no suite down by more than 3. Regressed: any suite
 * down by more than 3, or overall down by 2+. Anything in between is within noise at these sizes.
 */
export function compare(current: { overall: number; suites: Record<string, { score: number }> }, currentResults: Result[], baseline: { overall: number; suites: Record<string, { score: number }> }, baselineResults: Result[]) {
  const before = new Map(baselineResults.map(r => [r.id, r.pass]));
  const suites = Object.fromEntries(Object.keys(current.suites).filter(s => baseline.suites[s]).map(s => {
    const rs = currentResults.filter(r => r.suite === s && before.has(r.id));
    return [s, { before: baseline.suites[s]!.score, after: current.suites[s]!.score, delta: Math.round((current.suites[s]!.score - baseline.suites[s]!.score) * 10) / 10,
      fixed: rs.filter(r => r.pass && !before.get(r.id)).length, broken: rs.filter(r => !r.pass && before.get(r.id)).length }];
  }));
  const delta = Math.round((current.overall - baseline.overall) * 10) / 10, worst = Math.min(0, ...Object.values(suites).map(s => s.delta));
  const verdict = worst < -3 || delta <= -2 ? "regressed" : delta >= 2 ? "improved" : "no clear change";
  return { verdict, overall: { before: baseline.overall, after: current.overall, delta }, suites };
}
