import { resolve } from "node:path";
import { args, jsonl } from "../io";
import { checkInsight } from "./check";
import type { InsightExample } from "./generate";

/** Scores Kaggle generations.jsonl with the same hardcoded checker the teacher had to pass. */
export function scoreInsights(rows: InsightExample[], generations: { id: string; text: string; elapsedMs: number; error?: string }[]) {
  const byId = new Map(rows.map(r => [r.id, r]));
  const missing = generations.filter(g => !byId.has(g.id)).map(g => g.id);
  if (missing.length) throw new Error(`Generations for unknown rows: ${missing.slice(0, 3).join(", ")}`);
  const scored = generations.map(g => ({ ...g, row: byId.get(g.id)!, check: g.error ? { ok: false, reasons: [g.error], words: 0 } : checkInsight(g.text, byId.get(g.id)!.features) }));
  const pct = (n: number, d: number) => d ? Math.round(n / d * 1000) / 10 : 0;
  const latency = scored.map(s => s.elapsedMs).sort((a, b) => a - b);
  const reasons = new Map<string, number>();
  for (const s of scored) for (const r of s.check.reasons) { const key = r.replace(/\b(?:[KQRBN]?[a-h]?[1-8]?x?[a-h][1-8](?:=[QRBN])?[+#]?|O-O(?:-O)?)\b/g, "_").replace(/\d+/g, "#"); reasons.set(key, (reasons.get(key) ?? 0) + 1); }
  return {
    rows: scored.length, acceptedPct: pct(scored.filter(s => s.check.ok).length, scored.length),
    byPhase: Object.fromEntries(["opening", "middlegame", "endgame"].map(p => { const g = scored.filter(s => s.row.phase === p); return [p, { rows: g.length, acceptedPct: pct(g.filter(s => s.check.ok).length, g.length) }]; })),
    latencyMs: { p50: latency[Math.floor(latency.length / 2)] ?? null, p90: latency[Math.floor(latency.length * .9)] ?? null },
    topReasons: [...reasons].sort((a, b) => b[1] - a[1]).slice(0, 10),
    note: "Kaggle GPU latency is not the app's latency: re-measure p50 locally against the <2s gate before shipping.",
    failures: scored.filter(s => !s.check.ok).slice(0, 5).map(s => ({ id: s.id, text: s.text, reasons: s.check.reasons })),
  };
}

if (import.meta.main) {
  const a = args({ dataset: { type: "string" }, generations: { type: "string" } });
  if (!a.dataset || !a.generations) throw new Error("Usage: bun finetune/insights/evaluate.ts --dataset <dir> --generations <generations.jsonl>");
  const rows = await jsonl<InsightExample>(resolve(String(a.dataset), "test.jsonl"));
  console.log(JSON.stringify(scoreInsights(rows, await jsonl(resolve(String(a.generations)))), null, 2));
}
