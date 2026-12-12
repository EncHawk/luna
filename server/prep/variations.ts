import { mainContinuation, nodeAt } from "../../shared/move-tree";
import { prepFen, type Chapter, type ExploredPosition, type GamePhase, type VariationBranch, type VariationGroup, type VariationsResult } from "../../shared/prep";
import type { Score } from "../../shared/types";
import { Position } from "../chess/position";
import { formationInsights } from "../facts/formations";
import type { Theory } from "./theory";

/** Hard bounds: this is a lookup over data already on disk, never an open-ended search. */
export const VARIATION_LIMITS = { points: 8, mainlinePlies: 7, perGroup: 5, perSource: 2, total: 24, plies: 16 } as const;
const VALUE = { n: 3, b: 3, r: 5, q: 9 } as const;
const FORMATION_NAMES: Record<string, string> = { iqp: "isolated queen pawn", hanging: "hanging pawns", carlsbad: "Carlsbad-type structure", maroczy: "Maroczy bind", hedgehog: "hedgehog shell", "kid-chain": "King's Indian pawn chain", "french-chain": "French pawn chain" };
const side = (color: string) => color === "w" ? "White" : "Black";

export interface Outline { phase: GamePhase; queensOff: boolean; labels: string[]; imbalance: string | null; nonPawn: number; features: string[]; summary: string }
/** Phase from material alone: queens off and little left is an endgame; early and nearly full is still the opening. */
export function phaseOf(position: Position): { phase: GamePhase; queensOff: boolean; nonPawn: number } {
  const { counts } = position.material();
  const total = (["w", "b"] as const).reduce((sum, color) => sum + (Object.keys(VALUE) as (keyof typeof VALUE)[]).reduce((inner, type) => inner + counts[color][type] * VALUE[type], 0), 0);
  const queensOff = counts.w.q + counts.b.q === 0, fullmove = Number(position.fen().split(" ")[5] ?? "1");
  const phase: GamePhase = total <= 20 || (queensOff && total <= 26) ? "endgame" : fullmove <= 12 && total >= 52 ? "opening" : "middlegame";
  return { phase, queensOff, nonPawn: total };
}
/** Structure/material description of a resulting position, with comparable feature keys. */
/** `settled` is false when the line stops on a capture or check, where material counts are mid-exchange and not reported. */
export function outlineOf(position: Position, settled = true): Outline {
  const { phase, queensOff, nonPawn } = phaseOf(position), { counts } = position.material();
  const labels = formationInsights(position).map(item => { const [name, color] = [item.id.replace(/-[wb]$/, ""), item.id.slice(-1)]; return `${FORMATION_NAMES[name] ?? name} (${side(color)})`; });
  const features = [`phase:${phase}`, ...(queensOff ? ["queens off"] : []), ...labels];
  const imbalances: string[] = [], pairs: string[] = [];
  for (const color of settled ? (["w", "b"] as const) : []) {
    const other = color === "w" ? "b" : "w", mine = counts[color], theirs = counts[other];
    if (mine.b >= 2 && theirs.b < 2) pairs.push(`${side(color)} has the bishop pair`);
    const pawns = mine.p - theirs.p; if (pawns >= 1) imbalances.push(`${side(color)} is ${pawns} pawn${pawns > 1 ? "s" : ""} up`);
    const exchange = (mine.r - theirs.r) - ((theirs.b + theirs.n) - (mine.b + mine.n)); if (exchange >= 1 && mine.r > theirs.r && mine.b + mine.n < theirs.b + theirs.n) imbalances.push(`${side(color)} has the exchange`);
  }
  imbalances.push(...pairs); features.push(...imbalances);
  const phaseName = phase[0]!.toUpperCase() + phase.slice(1);
  return { phase, queensOff, labels, imbalance: imbalances[0] ?? null, nonPawn, features, summary: `${phaseName}${queensOff && phase !== "endgame" ? ", queens off" : ""}${labels.length ? ` · ${labels.slice(0, 2).join(", ")}` : ""}${imbalances.length ? ` · ${imbalances[0]}` : ""}` };
}

interface RawBranch { source: VariationBranch["source"]; first: string; line: string[]; score: Score | null; depth: number | null }
/** Follow the most-named book move key-by-key (works across transpositions), at most `plies` deep. */
function bookLine(theory: Theory, fen: string, first: string, plies: number): string[] {
  const line = [first]; let pos = Position.fromStrictFen(fen).play(first);
  while (line.length < plies) {
    const options = [...(theory.positions.get(prepFen(pos.fen()))?.moves.values() ?? [])].sort((a, b) => b.names.length - a.names.length || a.uci.localeCompare(b.uci));
    const next = options[0]; if (!next) break; line.push(next.uci); pos = pos.play(next.uci);
  }
  return line;
}
const followStudy = (chapter: Chapter, path: string[], uci: string, plies: number) => [uci, ...mainContinuation(chapter, [...path, uci])].slice(0, plies);
const sanLine = (fen: string, line: readonly string[]) => { let pos = Position.fromStrictFen(fen); return line.map(uci => { const move = pos.legalMoves().find(item => item.uci === uci); if (!move) throw new Error("illegal"); pos = pos.play(uci); return move.san; }); };
const sourceRank = { study: 0, engine: 1, book: 2 } as const;

export interface VariationsInput { chapter: Chapter; path: string[]; theory: Theory; explored: readonly ExploredPosition[] }
/** Divergence points: the current node, explored positions, then the main continuation a few plies on. */
export function divergencePoints({ chapter, path, explored }: Pick<VariationsInput, "chapter" | "path" | "explored">): string[][] {
  const points: string[][] = [path];
  for (const result of explored) if (nodeAt(chapter, result.path) || !result.path.length) points.push([...result.path]);
  const main = mainContinuation(chapter, path);
  for (let ply = 1; ply <= Math.min(main.length, VARIATION_LIMITS.mainlinePlies); ply++) points.push([...path, ...main.slice(0, ply)]);
  const seen = new Set<string>();
  return points.filter(point => { const id = point.join(" "); if (seen.has(id)) return false; seen.add(id); return true; }).slice(0, VARIATION_LIMITS.points);
}
export function variationGroups(input: VariationsInput): VariationsResult {
  const { chapter, path, theory, explored } = input, groups: VariationGroup[] = [];
  let total = 0, truncated = false;
  const points = divergencePoints(input);
  for (const [pointIndex, point] of points.entries()) {
    let pos: Position;
    try { pos = Position.fromStrictFen(chapter.initialFen); for (const uci of point) pos = pos.play(uci); } catch { continue; }
    const fen = pos.fen(), result = explored.find(item => prepFen(item.analysis.fen) === prepFen(fen));
    const node = point.length ? nodeAt(chapter, point) : { children: chapter.children };
    const raw: RawBranch[] = [];
    for (const child of node?.children ?? []) raw.push({ source: "study", first: child.uci, line: followStudy(chapter, point, child.uci, VARIATION_LIMITS.plies), score: null, depth: null });
    for (const line of result?.analysis.lines ?? []) raw.push({ source: "engine", first: line.move.uci, line: line.pvUci.slice(0, VARIATION_LIMITS.plies), score: line.score, depth: line.depth });
    const chosen = new Set(raw.map(item => item.first));
    for (const move of theory.at(fen).moves) if (!chosen.has(move.uci)) raw.push({ source: "book", first: move.uci, line: bookLine(theory, fen, move.uci, VARIATION_LIMITS.plies), score: null, depth: null });
    // Merge branches that end on the same position (a transposition inside the tree); keep the strongest source.
    const byEnd = new Map<string, { main: RawBranch; also: RawBranch[] }>(), outcomes = new Map<RawBranch, { fen: string; san: string[]; outline: Outline }>();
    for (const branch of raw.sort((a, b) => sourceRank[a.source] - sourceRank[b.source])) {
      try {
        let end = Position.fromStrictFen(fen); for (const uci of branch.line) end = end.play(uci);
        const san = sanLine(fen, branch.line);
        outcomes.set(branch, { fen: end.fen(), san, outline: outlineOf(end, !/[x+#]/.test(san.at(-1) ?? "")) });
        const key = prepFen(end.fen()), existing = byEnd.get(key);
        if (existing) existing.also.push(branch); else byEnd.set(key, { main: branch, also: [] });
      } catch { /* an unverifiable branch is dropped, never shown */ }
    }
    let kept = [...byEnd.values()];
    const take = new Map<string, number>(); kept = kept.filter(item => { const used = take.get(item.main.source) ?? 0; if (used >= VARIATION_LIMITS.perSource + (item.main.source === "study" ? 1 : 0)) return false; take.set(item.main.source, used + 1); return true; }).slice(0, VARIATION_LIMITS.perGroup);
    if (kept.length < 2) continue;
    const instead = kept.find(item => item.main.source === "study")?.main ?? kept[0]!.main;
    const features = new Map(kept.map(item => [item.main, outcomes.get(item.main)!.outline.features] as const));
    const branches: VariationBranch[] = kept.map(({ main, also }) => {
      const outcome = outcomes.get(main)!, others = new Set(kept.filter(item => item.main !== main).flatMap(item => features.get(item.main)!));
      const san = outcome.san, key = prepFen(outcome.fen), cached = explored.find(item => prepFen(item.analysis.fen) === key);
      const named = theory.arrivals.get(key)?.map(arrival => arrival.ending[0]).find(Boolean);
      const score = main.score ?? cached?.analysis.score ?? null, depth = main.depth ?? (cached ? cached.analysis.depth : null);
      return {
        id: `${point.join(".")}|${main.source}|${main.first}`, source: main.source, first: { uci: main.first, san: san[0]! },
        instead: main === instead ? null : { uci: instead.first, san: outcomes.get(instead)!.san[0]! },
        line: { uci: main.line, san }, end: { fen: outcome.fen, phase: outcome.outline.phase, queensOff: outcome.outline.queensOff, labels: outcome.outline.labels, imbalance: outcome.outline.imbalance, summary: outcome.outline.summary },
        score, depth, unique: outcome.outline.features.filter(feature => !others.has(feature)),
        alsoVia: also.map(item => ({ source: item.source, san: outcomes.get(item)!.san[0]! })), namedAs: named ? `${named.name} (${named.eco})` : null,
        preview: { fenBefore: fen, line: main.line, maxPlies: VARIATION_LIMITS.plies, label: outcome.outline.summary },
      };
    });
    total += branches.length;
    groups.push({ id: point.join("."), path: point, fen, after: afterText(chapter, point), branches });
    if (total >= VARIATION_LIMITS.total) { truncated = pointIndex < points.length - 1; break; }
  }
  return { groups, truncated };
}
function afterText(chapter: Chapter, path: string[]) {
  if (!path.length) return "the starting position";
  try { const sans = sanLine(chapter.initialFen, path); const first = Number(chapter.initialFen.split(" ")[5] ?? "1"), white = chapter.initialFen.split(" ")[1] !== "b"; return `after ${sans.map((san, index) => { const ply = index + (white ? 0 : 1); return ply % 2 === 0 ? `${first + ply / 2}.${san}` : index === 0 ? `${first}...${san}` : san; }).join(" ")}`; } catch { return `after ${path.length} plies`; }
}
