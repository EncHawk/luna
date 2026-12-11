import { AppError } from "../../shared/errors";
import { addLine, nodeAt, type MoveTree } from "../../shared/move-tree";
import { exploreOptionsSchema, prepFen, type Chapter, type Exploration, type ExploredPosition, type ExploreOptions, type PrepInsight } from "../../shared/prep";
import type { AnalysisProgress, AnalysisResult, AnalyzeOptions } from "../../shared/types";
import { forSide } from "../../shared/winprob";
import { Position } from "../chess/position";
import { naturalCandidate } from "../chess/prep-mistake";
import { classifyAnalysis } from "../facts/classify";
import { buildEvidencePacket } from "../facts";
import { verificationContext } from "../facts/narration";
import { prepAlternative, prepWalkthrough } from "../narrator/prep";
import { middlegameInsights } from "./insights";
import type { Theory } from "./theory";
interface Searcher { analyze(fen: string, options: AnalyzeOptions, progress?: (value: AnalysisProgress) => void): Promise<AnalysisResult> }
export function positionAt(chapter: Pick<Chapter, "initialFen">, path: string[]) { let pos = Position.fromStrictFen(chapter.initialFen); for (const move of path) pos = pos.play(move); return pos; }
export function startExploration(chapter: Chapter, path: string[], options: ExploreOptions): Exploration {
  if (path.length && !nodeAt(chapter, path)) throw new AppError("bad_request", "Select an existing chapter node");
  positionAt(chapter, path);
  return { id: crypto.randomUUID(), chapterId: chapter.id, initialFen: chapter.initialFen, options: exploreOptionsSchema.parse(options), frontier: [{ path, ply: 0 }], visited: [], results: [], status: "paused", elapsedMs: 0 };
}
export function graftExploration(chapter: Chapter, result: ExploredPosition, options: ExploreOptions, remaining = options.maxPlies): Chapter {
  let root = Position.fromStrictFen(chapter.initialFen);
  const pathEntries = result.path.map(uci => { const move = root.legalMoves().find(move => move.uci === uci)!; root = root.play(uci); return { uci, san: move.san, fen: root.fen() }; });
  let tree: MoveTree = addLine(chapter, [], pathEntries);
  for (const line of result.analysis.lines.slice(0, options.branching)) {
    let pos = Position.fromStrictFen(result.analysis.fen);
    const entries = line.pvUci.slice(0, Math.max(0, remaining)).map(uci => { const move = pos.legalMoves().find(m => m.uci === uci); if (!move) throw new AppError("engine_crashed", "Illegal exploration PV"); pos = pos.play(uci); return { uci, san: move.san, fen: pos.fen() }; });
    tree = addLine(tree, result.path, entries);
  }
  return { ...chapter, children: tagNewNodes(tree, chapter, "engine").children };
}
export function tagNewNodes(tree: MoveTree, previous: MoveTree, status: "engine" | "practice"): MoveTree {
  const visit = (nodes: Chapter["children"], path: string[]): Chapter["children"] => nodes.map(node => {
    const here = [...path, node.uci]; return { ...node, ...(!nodeAt(previous, here) ? { prepStatus: status } : {}), children: visit(node.children, here) };
  });
  return { children: visit(tree.children, []) };
}
export function repertoireIndex(chapters: Chapter[], includeEngine = false) {
  const index = new Map<string, Set<string>>();
  for (const chapter of chapters) if (chapter.repertoire) {
    const visit = (nodes: Chapter["children"], fen: string) => {
      const key = `${chapter.repertoire}:${prepFen(fen)}`, moves = index.get(key) ?? new Set<string>();
      nodes.filter(node => !node.prepStatus || ["theory", "repertoire", ...(includeEngine ? ["engine"] : [])].includes(node.prepStatus)).forEach(node => moves.add(node.uci)); index.set(key, moves);
      for (const node of nodes) visit(node.children, node.fen);
    }; visit(chapter.children, chapter.initialFen);
  }
  return index;
}
export function repertoireMoves(chapters: Chapter[], fen: string) {
  const index = repertoireIndex(chapters, true); return new Set([...(index.get(`w:${prepFen(fen)}`) ?? []), ...(index.get(`b:${prepFen(fen)}`) ?? [])]);
}
/** No timers survive an explicit run. Persistence owns I/O; the scheduler owns only chess/JSON. */
export async function explore(chapter: Chapter, snapshot: Exploration, engine: Searcher, theory: Theory, prepared: (fen: string) => Set<string>, signal: AbortSignal,
  persist: (snapshot: Exploration, result?: ExploredPosition, remaining?: number) => void,
  emit: (event: string, value: unknown) => void) {
  if (snapshot.chapterId !== chapter.id || snapshot.initialFen !== chapter.initialFen) throw new AppError("bad_request", "Exploration belongs to a different chapter position");
  const options = exploreOptionsSchema.parse(snapshot.options), started = performance.now(), timeout = new AbortController();
  const timer = setTimeout(() => timeout.abort(), options.totalMs), combined = AbortSignal.any([signal, timeout.signal]);
  const makeInsight = (kind: PrepInsight["kind"], fen: string, text: string, source: PrepInsight["source"] = "engine", squares: PrepInsight["squares"] = []): PrepInsight => ({ id: `${kind}-${crypto.randomUUID()}`, kind, fen, text, squares, source });
  snapshot.status = "running"; persist(snapshot); emit("snapshot", snapshot);
  try {
    while (snapshot.frontier.length && snapshot.results.length < options.maxPositions) {
      combined.throwIfAborted();
      if (performance.now() - started >= options.totalMs) { snapshot.status = "paused"; return snapshot; }
      const item = snapshot.frontier[0]!, pos = positionAt(chapter, item.path), key = prepFen(pos.fen());
      if (snapshot.visited.includes(key)) { snapshot.frontier.shift(); persist(snapshot); continue; }
      const analysis = await engine.analyze(pos.fen(), { depth: options.depth, multipv: options.multipv, ...(options.movetime ? { movetime: options.movetime } : {}), ...(options.nodes ? { nodeLimit: options.nodes } : {}), signal: combined }, progress => emit("progress", { path: item.path, ...progress }));
      combined.throwIfAborted();
      const packet = buildEvidencePacket(pos, analysis), best = analysis.lines[0], second = analysis.lines[1];
      const insights: PrepInsight[] = middlegameInsights(pos), narration: ExploredPosition["narration"] = analysis.lines.map(line => ({ title: `Engine line ${line.rank}`, score: line.score, ...prepAlternative(packet, line.rank, verificationContext) }));
      if (best && second) {
        const gap = forSide(best.score, pos.turn).winPct - forSide(second.score, pos.turn).winPct;
        if (gap >= 15) insights.push(makeInsight("critical", pos.fen(), `Critical position: the first choice leads the second by ${gap.toFixed(1)} expected-score points.`, "engine", [best.move.from, best.move.to]));
      }
      if (best && !theory.contains(pos.fen(), best.move.uci)) insights.push(makeInsight("novelty", pos.fen(), "Engine novelty relative to the bundled CC0 theory, not a claim of historical novelty.", "engine", [best.move.from, best.move.to]));
      if (chapter.repertoire && pos.turn !== chapter.repertoire && best) for (const line of analysis.lines) {
        const gap = forSide(best.score, pos.turn).winPct - forSide(line.score, pos.turn).winPct;
        if (!theory.contains(pos.fen(), line.move.uci) && !prepared(pos.fen()).has(line.move.uci) && gap <= 5) insights.push(makeInsight("surprise", pos.fen(), `Unprepared non-book opponent try within ${Math.max(0, gap).toFixed(1)} expected-score points of best; inspect its verified line.`, "engine", [line.move.from, line.move.to]));
      }
      if (item.heuristic) insights.push(makeInsight("surprise", pos.fen(), "Natural-looking opponent candidate selected by a move heuristic, not human-frequency data.", "heuristic"));
      if (item.path.length) {
        const parent = positionAt(chapter, item.path.slice(0, -1)), previous = snapshot.results.find(result => prepFen(result.analysis.fen) === prepFen(parent.fen()));
        const move = parent.legalMoves().find(move => move.uci === item.path.at(-1));
        if (previous && move && previous.analysis.score && analysis.score) {
          const verdict = classifyAnalysis(previous.analysis, analysis, move, parent.turn);
          if (verdict.loss >= 5) insights.push(makeInsight("evalSwing", pos.fen(), `Across these search horizons the mover loses ${verdict.loss.toFixed(1)} expected-score points (${verdict.classification}).`));
          if (item.heuristic && verdict.loss >= 5 && analysis.lines[0]) {
            const refutation = buildEvidencePacket(parent, previous.analysis, move.uci, undefined, undefined, analysis);
            insights.push(makeInsight("trap", parent.fen(), "Heuristic try has an engine-verified refutation; the replay below supplies the exact moves."));
            narration.push({ title: "Verified refutation of heuristic try", score: analysis.score, ...prepWalkthrough(refutation, verificationContext(refutation)) });
          }
        }
      }
      const result: ExploredPosition = { path: [...item.path], analysis, insights, narration };
      snapshot.frontier.shift(); snapshot.visited.push(key); snapshot.results.push(result);
      if (item.ply < options.maxPlies && best) {
        const choices = analysis.lines.slice(0, options.branching).map(line => ({ uci: line.move.uci, heuristic: false }));
        const natural = chapter.repertoire && pos.turn !== chapter.repertoire ? naturalCandidate(pos, choices.map(choice => choice.uci)) : null;
        if (natural) choices.push({ uci: natural.uci, heuristic: true });
        for (const choice of choices) snapshot.frontier.push({ path: [...item.path, choice.uci], ply: item.ply + 1, ...(choice.heuristic ? { heuristic: true } : {}) });
      }
      persist(snapshot, result, options.maxPlies - item.ply); emit("position", result);
    }
    snapshot.status = "complete";
  } catch (error) {
    snapshot.status = "paused";
    if (!combined.aborted) throw error;
  } finally {
    clearTimeout(timer); snapshot.elapsedMs += performance.now() - started; persist(snapshot); emit("snapshot", snapshot);
  }
  return snapshot;
}
