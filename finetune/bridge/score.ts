#!/usr/bin/env bun
/**
 * Scores bridge generations exactly, per stage and task, like the paper's table 10.
 *
 *   bun finetune/bridge/score.ts <generations-stage*.jsonl ...>
 *
 * Each line is {id, stage, task, check, output}; a case passes when the check string parsed out of
 * the output equals the row's own check string.
 */
import { extractCheck, type Task } from "./qa";

export interface Generation { id: string; stage: string; task: Task; check: string; output: string }

export function score(rows: Generation[]) {
  const by = (key: (g: Generation) => string) => {
    const out: Record<string, { pass: number; total: number; accuracy: number }> = {};
    for (const g of rows) {
      const k = key(g);
      const cell = out[k] ??= { pass: 0, total: 0, accuracy: 0 };
      cell.total++;
      if (extractCheck(g.task, g.output) === g.check) cell.pass++;
    }
    for (const cell of Object.values(out)) cell.accuracy = Math.round((cell.pass / cell.total) * 10_000) / 100;
    return out;
  };
  return { stages: by(g => g.stage), tasks: by(g => `${g.stage}/${g.task}`) };
}

if (import.meta.main) {
  const report: Record<string, ReturnType<typeof score>> = {};
  for (const file of Bun.argv.slice(2)) {
    const rows = (await Bun.file(file).text()).split("\n").filter(Boolean).map(l => JSON.parse(l) as Generation);
    report[file.split("/").pop()!] = score(rows);
  }
  console.log(JSON.stringify(report, null, 2));
}
