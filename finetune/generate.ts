import { mkdir } from "node:fs/promises";
import { resolve } from "node:path";
import { evidenceFor } from "../server/http/handlers/evidence";
import type { EvidencePacket, ExplainRequest } from "../shared/types";
import { PROMPT_VERSION } from "../server/narrator/prompts";
import { benchmarks, choosePositions, fromGames, fromOpenings } from "./sources";
import { factsFor, fenKey, formatLfm2, hash, makeExample, score, splitFor, targets, type Example } from "./core";
import { draftMessages } from "../server/narrator/prompts";
import { args, atomic, engine, gitSha, integer, interrupts, writeJsonl } from "./io";
import { teacherDraft, type Teacher } from "./teacher";

export interface DatasetOptions {
  out: string; stockfish: string; limit: number; seed: string; depth: number; multipv: number;
  variants: number; movetime?: number; gamesDb?: string; teacher?: Teacher; teacherAttempts: number;
}
export async function generate(options: DatasetOptions) {
  const openings = await Bun.file(new URL("../vendor/chess-openings/openings.tsv", import.meta.url)).text();
  const positions = choosePositions(fromOpenings(openings), options.gamesDb ? fromGames(options.gamesDb) : [], options.seed, options.limit);
  const sha = await gitSha();
  const config = { ...options, out: undefined, gitSha: sha, promptVersion: PROMPT_VERSION, openingsSha256: hash(openings), positionsSha256: hash(JSON.stringify(positions)) };
  const fingerprint = hash(JSON.stringify(config));
  const planPath = resolve(options.out, "plan.json"), plan = Bun.file(planPath);
  if (await plan.exists() && (await plan.json()).fingerprint !== fingerprint) throw new Error("Resume config/source/SHA mismatch: choose a new output directory");
  await mkdir(resolve(options.out, "checkpoints"), { recursive: true });
  await atomic(planPath, { fingerprint, config, positions });
  const lifecycle = interrupts(), { pool, analyzer } = engine(options.stockfish, options.depth, options.multipv, options.movetime);
  const records: Example[] = [], benchmarkRecords: Example[] = [];
  const counts = { positions: 0, candidates: 0, rejected: 0, teacherAttempts: 0, teacherAccepted: 0, teacherErrors: [] as string[] };
  try {
    await pool.start();
    for (const item of [...positions, ...benchmarks]) {
      lifecycle.signal.throwIfAborted();
      const benchmark = item.source === "benchmark";
      const key = hash(JSON.stringify([item, fingerprint]));
      const checkpoint = resolve(options.out, "checkpoints", key + ".json");
      let saved: { packet: EvidencePacket; rows: Example[]; candidates: number; rejected: number; teacherAttempts: number; teacherAccepted: number; teacherErrors: string[] };
      if (await Bun.file(checkpoint).exists()) saved = await Bun.file(checkpoint).json();
      else {
        const input = { fen: item.fen, ...(item.lastMove ? { lastMove: item.lastMove } : {}), ...(item.move ? { move: item.move } : {}), depth: options.depth, multipv: options.multipv };
        const packet = await evidenceFor(input, analyzer, lifecycle.signal);
        saved = { packet, rows: [], candidates: 0, rejected: 0, teacherAttempts: 0, teacherAccepted: 0, teacherErrors: [] };
        for (const level of benchmark ? ["intermediate"] as const : ["beginner", "intermediate", "advanced"] as const) {
          const request: ExplainRequest = { ...input, type: "type" in item ? item.type as ExplainRequest["type"] : item.move ? "why_mistake" : "why_best", level };
          const split = benchmark ? "test" : splitFor(item.fen, options.seed);
          const proposed = targets(packet, request);
          saved.candidates += proposed.candidates; saved.rejected += proposed.rejected;
          for (const target of proposed.accepted.slice(0, benchmark ? 1 : options.variants)) saved.rows.push(makeExample(packet, request, item.source, options.seed, target, "narrative", "template", split));
          // Teach the exact generic wrapper prompt too; never teacher-distill validation/test.
          if (!benchmark && level === "intermediate") for (const target of targets(packet, request, "wrapper").accepted.slice(0, 1)) saved.rows.push(makeExample(packet, request, item.source, options.seed, target, "wrapper"));
          if (!benchmark && split === "train" && options.teacher) for (let i = 0; i < options.teacherAttempts; i++) {
            saved.teacherAttempts++;
            try {
              const { context, claims } = factsFor(packet, request);
              const target = await teacherDraft(options.teacher, draftMessages(packet, claims, request, context), lifecycle.signal);
              if (score(target, packet, request).accepted) { saved.rows.push(makeExample(packet, request, item.source, options.seed, target, "narrative", "teacher")); saved.teacherAccepted++; }
            } catch (error) { lifecycle.signal.throwIfAborted(); saved.teacherErrors.push(String(error)); }
          }
        }
        // One completed position is one atomic resume unit; interrupted positions get replayed.
        saved.rows = [...new Map(saved.rows.map(r => [r.id, r])).values()];
        await atomic(checkpoint, saved);
      }
      (benchmark ? benchmarkRecords : records).push(...saved.rows);
      if (!benchmark) counts.positions++;
      counts.candidates += saved.candidates; counts.rejected += saved.rejected;
      counts.teacherAttempts += saved.teacherAttempts; counts.teacherAccepted += saved.teacherAccepted; counts.teacherErrors.push(...saved.teacherErrors);
      console.error(JSON.stringify({ position: counts.positions, benchmark, source: item.source, examples: saved.rows.length }));
    }
    for (const split of ["train", "val", "test"] as const) await writeJsonl(resolve(options.out, split + ".jsonl"), records.filter(r => r.split === split));
    await writeJsonl(resolve(options.out, "benchmarks.jsonl"), benchmarkRecords);
    const sample = records[0];
    if (!sample) throw new Error("No verifier-passing targets; inspect checkpoints");
    const prompt = sample.messages.slice(0, -1);
    await atomic(resolve(options.out, "template-parity.json"), { messages: prompt, generationPrompt: formatLfm2(prompt), trainingText: formatLfm2(sample.messages, false) });
    const manifest = { schema: "luna.finetune.v1", fingerprint, config, engine: pool.name, counts, examples: records.length,
      splits: Object.fromEntries(["train", "val", "test"].map(s => [s, records.filter(r => r.split === s).length])),
      kinds: Object.fromEntries(["narrative", "wrapper"].map(k => [k, records.filter(r => r.kind === k).length])),
      benchmarkExamples: benchmarkRecords.length, uniqueFens: new Set(records.map(r => fenKey(r.request.fen))).size,
      note: "Fixed depth + one thread + fresh hash; movetime runs are not bitwise deterministic. Checkpoints freeze actual evidence. Benchmarks are held out; no imported game identity fields." };
    await atomic(resolve(options.out, "manifest.json"), manifest);
    console.log(JSON.stringify(manifest, null, 2));
    return manifest;
  } finally { await pool.kill(); lifecycle.close(); }
}
if (import.meta.main) {
  const a = args({ out: { type: "string" }, limit: { type: "string" }, depth: { type: "string" }, multipv: { type: "string" }, seed: { type: "string" }, variants: { type: "string" }, stockfish: { type: "string" }, "movetime-ms": { type: "string" }, "games-db": { type: "string" }, "teacher-url": { type: "string" }, "teacher-model": { type: "string" }, "teacher-ollama": { type: "boolean" }, "teacher-attempts": { type: "string" } });
  if (!a.out) throw new Error("Required: --out /path/to/new/dataset (no writes to fixtures or app DB)");
  await generate({ out: resolve(String(a.out)), stockfish: String(a.stockfish ?? process.env.STOCKFISH_PATH ?? "stockfish"), limit: integer(a.limit, 350), depth: integer(a.depth, 18, 1, 30), multipv: integer(a.multipv, 3, 1, 5), seed: String(a.seed ?? "luna-v1"), variants: integer(a.variants, 2, 1, 10), teacherAttempts: integer(a["teacher-attempts"], 1, 0, 3),
    ...(a["movetime-ms"] ? { movetime: integer(a["movetime-ms"], 1000, 1, 30000) } : {}), ...(a["games-db"] ? { gamesDb: resolve(String(a["games-db"])) } : {}),
    ...(a["teacher-url"] ? { teacher: { url: String(a["teacher-url"]), model: String(a["teacher-model"] ?? "gemma4:e2b"), ollama: !!a["teacher-ollama"] } } : {}),
  });
}
