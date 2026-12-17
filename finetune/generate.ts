import { mkdir } from "node:fs/promises";
import { resolve } from "node:path";
import { evidenceFor } from "../server/http/handlers/evidence";
import type { EvidencePacket, ExplainRequest } from "../shared/types";
import { PROMPT_VERSION } from "../server/narrator/prompts";
import { authoredFixtures } from "./concept-fixtures";
import { conceptCoverage } from "./coverage";
import { Position } from "../server/chess/position";
import { benchmarks, choosePositions, fromGames, fromOpenings } from "./sources";
import { factsFor, fenKey, formatGemma4, hash, makeExample, score, splitForFamily, targets, type Example } from "./core";
import { selectionSchema } from "../server/narrator/render";
import { draftMessages } from "../server/narrator/prompts";
import { args, atomic, engine, gitSha, integer, interrupts, writeJsonl } from "./io";
import { teacherDraft, type Teacher } from "./teacher";
export interface DatasetOptions {
    out: string;
    workDir?: string;
    stockfish: string;
    limit: number;
    seed: string;
    depth: number;
    multipv: number;
    pvPositions?: number;
    movetime?: number;
    gamesDb?: string;
    teacher?: Teacher;
    teacherAttempts: number;
}
export async function generate(options: DatasetOptions) {
    const openings = await Bun.file(new URL("../vendor/chess-openings/openings.tsv", import.meta.url)).text();
    const benchmarkFens = new Set(benchmarks.map(p => fenKey(p.fen)));
    const authored = authoredFixtures(options.seed, Math.floor(options.limit * .25)).filter(p => !benchmarkFens.has(fenKey(p.fen)));
    const repository = choosePositions(fromOpenings(openings), options.gamesDb ? fromGames(options.gamesDb) : [], options.seed, options.limit, false);
    const reserved = new Set(authored.map(p => fenKey(p.fen)));
    const positions = [...authored, ...repository.filter(p => !reserved.has(fenKey(p.fen)))];
    const sha = await gitSha();
    const config = { chatFormat: "gemma4", targetModel: "google/gemma-4-E2B-it", ...options, out: undefined, workDir: undefined, gitSha: sha, promptVersion: PROMPT_VERSION, openingsSha256: hash(openings), positionsSha256: hash(JSON.stringify(positions)) };
    const fingerprint = hash(JSON.stringify(config));
    const workDir = options.workDir ?? options.out;
    const planPath = resolve(workDir, "plan.json"), plan = Bun.file(planPath);
    if (await plan.exists() && (await plan.json()).fingerprint !== fingerprint)
        throw new Error("Resume config/source/SHA mismatch: choose a new output directory");
    await mkdir(resolve(workDir, "checkpoints"), { recursive: true });
    await atomic(planPath, { fingerprint, config, positions });
    const lifecycle = interrupts(), { pool, analyzer } = engine(options.stockfish, options.depth, options.multipv, options.movetime);
    const records: Example[] = [], benchmarkRecords: Example[] = [];
    const counts = { positions: 0, candidates: 0, rejected: 0, teacherAttempts: 0, teacherAccepted: 0, teacherErrors: [] as string[] };
    try {
        await pool.start();
        const work = [...positions, ...benchmarks], known = new Set(work.map(p => fenKey(p.fen)));
        for (let index = 0; index < work.length; index++) {
            const item = work[index]!;
            if (item.source !== "benchmark" && counts.positions >= options.limit)
                continue;
            lifecycle.signal.throwIfAborted();
            const benchmark = item.source === "benchmark";
            const key = hash(JSON.stringify([item, fingerprint]));
            const checkpoint = resolve(workDir, "checkpoints", key + ".json");
            let saved: {
                packet: EvidencePacket;
                rows: Example[];
                candidates: number;
                rejected: number;
                teacherAttempts: number;
                teacherAccepted: number;
                teacherErrors: string[];
            };
            if (await Bun.file(checkpoint).exists())
                saved = await Bun.file(checkpoint).json();
            else {
                const input = { fen: item.fen, ...(item.lastMove ? { lastMove: item.lastMove } : {}), ...(item.move ? { move: item.move } : {}), depth: options.depth, multipv: options.multipv };
                const packet = await evidenceFor(input, analyzer, lifecycle.signal);
                saved = { packet, rows: [], candidates: 0, rejected: 0, teacherAttempts: 0, teacherAccepted: 0, teacherErrors: [] };
                for (const level of benchmark ? ["intermediate"] as const : ["beginner", "intermediate", "advanced"] as const) {
                    const request: ExplainRequest = { ...input, type: "type" in item ? item.type as ExplainRequest["type"] : item.move ? "why_mistake" : "why_best", level };
                    const family = item.family ?? `${benchmark ? "benchmark" : "repo"}:${fenKey(item.fen)}`;
                    const split = benchmark ? "test" : splitForFamily(family, options.seed);
                    const source = benchmark ? "benchmark" : item.sourceKind ?? "repo_opening";
                    const proposed = targets(packet, request);
                    saved.candidates += proposed.candidates;
                    saved.rejected += proposed.rejected;
                    for (const target of proposed.accepted)
                        saved.rows.push(makeExample(packet, request, source, options.seed, target, "selection", "code", split, family, item.source));
                    if (!benchmark && split === "train" && options.teacher)
                        for (let i = 0; i < options.teacherAttempts; i++) {
                            saved.teacherAttempts++;
                            try {
                                const { context, claims, plan } = factsFor(packet, request);
                                const target = await teacherDraft(options.teacher, draftMessages(packet, claims, request, context), lifecycle.signal, selectionSchema(plan));
                                if (score(target, packet, request).accepted) {
                                    saved.rows.push(makeExample(packet, request, source, options.seed, target, "selection", "teacher", split, family, item.source));
                                    saved.teacherAccepted++;
                                }
                            }
                            catch (error) {
                                lifecycle.signal.throwIfAborted();
                                saved.teacherErrors.push(String(error));
                            }
                        }
                }
                // One completed position is one atomic resume unit; interrupted positions get replayed.
                saved.rows = [...new Map(saved.rows.map(r => [r.id, r])).values()];
                await atomic(checkpoint, saved);
            }
            if (!benchmark && !item.source.startsWith("engine-pv:") && item.sourceKind !== "authored_fixture" && (options.pvPositions ?? 0) > 0) {
                const extra: typeof positions = [];
                for (const line of saved.packet.lines) {
                    let p = Position.fromStrictFen(item.fen);
                    for (const [i, uci] of line.pvUci.entries()) {
                        const before = p;
                        p = p.play(uci);
                        if (![3, 6, 9].includes(i + 1) || !p.legalMoves().length)
                            continue;
                        const key = fenKey(p.fen());
                        if (known.has(key))
                            continue;
                        known.add(key);
                        extra.push({ source: `engine-pv:${item.source}:L${line.rank}@${i + 1}`, sourceKind: "repo_pv", ...(item.family ? { family: item.family } : {}), fen: p.fen(), ...(line.pvUci[i + 1] ? { move: line.pvUci[i + 1] } : {}), lastMove: { fenBefore: before.fen(), uci } });
                    }
                }
                work.splice(index + 1, 0, ...extra.slice(0, options.pvPositions));
            }
            (benchmark ? benchmarkRecords : records).push(...saved.rows);
            if (!benchmark)
                counts.positions++;
            counts.candidates += saved.candidates;
            counts.rejected += saved.rejected;
            counts.teacherAttempts += saved.teacherAttempts;
            counts.teacherAccepted += saved.teacherAccepted;
            counts.teacherErrors.push(...saved.teacherErrors);
            console.error(JSON.stringify({ position: counts.positions, benchmark, source: item.source, examples: saved.rows.length }));
        }
        for (const split of ["train", "val", "test"] as const)
            await writeJsonl(resolve(options.out, split + ".jsonl"), records.filter(r => r.split === split));
        await writeJsonl(resolve(options.out, "benchmarks.jsonl"), benchmarkRecords);
        const sample = records[0];
        if (!sample)
            throw new Error("No verifier-passing targets; inspect checkpoints");
        const prompt = sample.messages.slice(0, -1);
        await atomic(resolve(options.out, "template-parity.json"), { messages: prompt, generationPrompt: formatGemma4(prompt), trainingText: formatGemma4(sample.messages, false) });
        const sources = Object.fromEntries(["repo_opening", "repo_pv", "authored_fixture"].map(kind => [kind, records.filter(r => r.source === kind).length]));
        if ((sources.authored_fixture ?? 0) > records.length * .25)
            throw new Error("Authored examples exceed 25% cap");
        const coverage = conceptCoverage(records);
        await atomic(resolve(options.out, "coverage.json"), coverage);
        const manifest = { schema: "luna.concept-selection.v2", extraFields:{renderedExplanation:true,conceptFactsWithPhrasing:true,currentTrainingTarget:"JSON selection only"}, fingerprint, config, engine: pool.name, conceptCoverage: { allMeetMinimum: coverage.allMeetMinimum, minimum: coverage.minimum }, counts, examples: records.length, sources,
            splits: Object.fromEntries(["train", "val", "test"].map(s => [s, records.filter(r => r.split === s).length])),
            kinds: Object.fromEntries(["selection"].map(k => [k, records.filter(r => r.kind === k).length])),
            benchmarkExamples: benchmarkRecords.length, uniqueFens: new Set(records.map(r => fenKey(r.request.fen))).size,
            note: "Fixed depth + one thread + fresh hash; movetime runs are not bitwise deterministic. Checkpoints freeze actual evidence. Benchmarks are held out; no imported game identity fields." };
        await atomic(resolve(options.out, "manifest.json"), manifest);
        console.log(JSON.stringify(manifest, null, 2));
        return manifest;
    }
    finally {
        await pool.kill();
        lifecycle.close();
    }
}
if (import.meta.main) {
    const a = args({ out: { type: "string" }, "work-dir": { type: "string" }, limit: { type: "string" }, depth: { type: "string" }, multipv: { type: "string" }, seed: { type: "string" }, stockfish: { type: "string" }, "pv-positions": { type: "string" }, "movetime-ms": { type: "string" }, "games-db": { type: "string" }, "teacher-url": { type: "string" }, "teacher-model": { type: "string" }, "teacher-ollama": { type: "boolean" }, "teacher-attempts": { type: "string" } });
    if (!a.out)
        throw new Error("Required: --out /path/to/new/dataset (no writes to fixtures or app DB)");
    await generate({ out: resolve(String(a.out)), ...(a["work-dir"] ? { workDir: resolve(String(a["work-dir"])) } : {}), stockfish: String(a.stockfish ?? process.env.STOCKFISH_PATH ?? "stockfish"), limit: integer(a.limit, 800), depth: integer(a.depth, 18, 1, 30), multipv: integer(a.multipv, 3, 1, 5), seed: String(a.seed ?? "luna-v1"), teacherAttempts: integer(a["teacher-attempts"], 1, 0, 3), pvPositions: integer(a["pv-positions"], 2, 0, 12),
        ...(a["movetime-ms"] ? { movetime: integer(a["movetime-ms"], 1000, 1, 30000) } : {}), ...(a["games-db"] ? { gamesDb: resolve(String(a["games-db"])) } : {}),
        ...(a["teacher-url"] ? { teacher: { url: String(a["teacher-url"]), model: String(a["teacher-model"] ?? "gemma4:e2b"), ollama: !!a["teacher-ollama"] } } : {}),
    });
}
