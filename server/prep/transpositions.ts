import { AppError } from "../../shared/errors";
import { START_FEN } from "../../shared/constants";
import { addLine, nodeAt, type MoveTree } from "../../shared/move-tree";
import { prepFen, type Chapter, type ExploredPosition, type SharedPositionHit, type SharedPositionsResult, type UncoveredMove } from "../../shared/prep";
import type { OpeningLine } from "../../shared/openings";
import { Position } from "../chess/position";
import type { CatalogArrival, Theory } from "./theory";

/**
 * Cross-opening transposition detection. The position key is `prepFen`: placement + side to move + castling
 * rights + an en-passant square only when a capture is actually legal (chessops normalises it), with move
 * counters dropped. Two move orders therefore share a key exactly when they reach the same position.
 */
export function positionKey(fen: string): string {
  const ep = fen.split(" ")[3];
  // Stored node FENs come from Position and are already normalised; only a raw en-passant field needs re-reading.
  if (ep && ep !== "-") { try { return prepFen(Position.fromFen(fen).fen()); } catch { /* fall through to the literal key */ } }
  return prepFen(fen);
}

export interface ChapterArrival { chapterId: string; studyId: string; title: string; initialFen: string; path: string[]; sans: string[]; children: { uci: string; san: string }[]; leaf: boolean }
export type ChapterIndex = Map<string, ChapterArrival[]>;
const cache = new Map<string, { revision: number; entries: [string, ChapterArrival][] }>();
/** Every node of every chapter keyed by position. Per-chapter entries are cached by revision, so a save invalidates only that chapter. */
export function chapterIndex(chapters: readonly Chapter[]): ChapterIndex {
  const index: ChapterIndex = new Map();
  for (const chapter of chapters) {
    let hit = cache.get(chapter.id);
    if (!hit || hit.revision !== chapter.revision) {
      const entries: [string, ChapterArrival][] = [];
      const visit = (nodes: Chapter["children"], path: string[], sans: string[]) => {
        for (const node of nodes) {
          const here = [...path, node.uci], line = [...sans, node.san];
          entries.push([positionKey(node.fen), { chapterId: chapter.id, studyId: chapter.studyId, title: chapter.title, initialFen: chapter.initialFen, path: here, sans: line, children: node.children.map(child => ({ uci: child.uci, san: child.san })), leaf: !node.children.length }]);
          visit(node.children, here, line);
        }
      };
      visit(chapter.children, [], []); hit = { revision: chapter.revision, entries }; cache.set(chapter.id, hit);
    }
    for (const [key, arrival] of hit.entries) { const list = index.get(key) ?? []; list.push(arrival); index.set(key, list); }
  }
  return index;
}

const family = (name: string) => name.split(":")[0]!.trim();
const sameLine = (a: readonly string[], b: readonly string[]) => a.length === b.length && a.every((uci, index) => uci === b[index]);
/** The most specific catalog name for an arrival: a line ending exactly there, otherwise the shortest line running through it. */
function nameOf(arrival: CatalogArrival): OpeningLine | undefined {
  return arrival.ending[0] ?? [...arrival.lines].sort((a, b) => a.uci.length - b.uci.length)[0];
}
/** Deepest named catalog prefix along a route (null when the chapter does not start from the initial position). */
function routeOpening(theory: Theory, initialFen: string, route: readonly string[]): { eco: string; name: string } | null {
  if (positionKey(initialFen) !== positionKey(START_FEN)) return null;
  let pos = Position.fromStrictFen(initialFen), found: { eco: string; name: string } | null = null;
  for (const uci of route) { pos = pos.play(uci); found = theory.positions.get(positionKey(pos.fen()))?.names[0] ?? found; }
  return found;
}

export interface SharedQuery { where: SharedPositionHit["found"]["where"]; label: string; path: string[]; route: string[]; inChapter: boolean }
const priority = { current: 0, endpoint: 1, explored: 2, "engine-line": 3 } as const;
const kindRank = { "other-opening": 0, "other-chapter": 1, "move-order": 2 } as const;

/** Queries Prep Studio has "in hand": the current node, chapter endpoints, explored positions and every position along candidate PVs. */
export function sharedQueries(chapter: Chapter, path: readonly string[], explored: readonly ExploredPosition[], pvLines: readonly (readonly string[])[], maxLeaves = 40): SharedQuery[] {
  const queries: SharedQuery[] = [];
  if (path.length) queries.push({ where: "current", label: "the current position", path: [...path], route: [...path], inChapter: true });
  const leaves: string[][] = [];
  const walk = (nodes: Chapter["children"], here: string[]) => { for (const node of nodes) { const next = [...here, node.uci]; if (!node.children.length) leaves.push(next); else walk(node.children, next); if (leaves.length >= maxLeaves) return; } };
  walk(chapter.children, []);
  for (const leaf of leaves.slice(0, maxLeaves)) queries.push({ where: "endpoint", label: "the end of a line in this chapter", path: leaf, route: leaf, inChapter: true });
  for (const result of explored) if (result.path.length) queries.push({ where: "explored", label: `an explored position after ${result.path.length} plies`, path: [...result.path], route: [...result.path], inChapter: !!nodeAt(chapter, result.path) });
  pvLines.forEach((line, rank) => line.forEach((_, ply) => queries.push({ where: "engine-line", label: `engine line ${rank + 1}, move ${ply + 1}`, path: [...path], route: [...path, ...line.slice(0, ply + 1)], inChapter: false })));
  return queries;
}

export interface SharedContext { theory: Theory; chapter: Chapter; chapters: readonly Chapter[]; queries: readonly SharedQuery[]; limit?: number }
export function findSharedPositions({ theory, chapter, chapters, queries, limit = 24 }: SharedContext): SharedPositionsResult {
  const index = chapterIndex(chapters.some(item => item.id === chapter.id) ? chapters : [...chapters, chapter]);
  const hits = new Map<string, SharedPositionHit>(), replayed = new Map<string, { fen: string; san: string[] } | null>();
  const replay = (route: readonly string[]) => {
    const id = route.join(" ");
    if (!replayed.has(id)) {
      try { let pos = Position.fromStrictFen(chapter.initialFen); const san: string[] = []; for (const uci of route) { san.push(pos.legalMoves().find(move => move.uci === uci)!.san); pos = pos.play(uci); } replayed.set(id, { fen: pos.fen(), san }); }
      catch { replayed.set(id, null); }
    }
    return replayed.get(id)!;
  };
  let checked = 0;
  for (const query of queries) {
    const end = replay(query.route); if (!end) continue;
    checked++;
    const key = positionKey(end.fen), opening = routeOpening(theory, chapter.initialFen, query.route), routeFamily = opening ? family(opening.name) : null;
    const catalog = theory.arrivals.get(key) ?? [], mine = index.get(key) ?? [];
    const covering = mine.find(arrival => !(arrival.chapterId === chapter.id && sameLine(arrival.path, query.route)));
    const covers = (arrival: ChapterArrival) => ({ chapterId: arrival.chapterId, studyId: arrival.studyId, chapterTitle: arrival.title, path: arrival.path });
    // Moves the current chapter already plays from this position, wherever it reaches it.
    const known = new Set(mine.filter(arrival => arrival.chapterId === chapter.id).flatMap(arrival => arrival.children.map(child => child.uci)));
    const uncoveredFor = (): UncoveredMove[] => {
      const moves = new Map<string, UncoveredMove>();
      for (const move of theory.positions.get(key)?.moves.values() ?? []) if (!known.has(move.uci)) moves.set(move.uci, { uci: move.uci, san: move.san, names: move.names.slice(0, 3) });
      for (const arrival of mine) if (arrival.chapterId !== chapter.id) for (const child of arrival.children) if (!known.has(child.uci) && !moves.has(child.uci)) moves.set(child.uci, { uci: child.uci, san: child.san, names: [arrival.title] });
      return [...moves.values()].slice(0, 8);
    };
    const add = (kind: SharedPositionHit["kind"], other: SharedPositionHit["other"]) => {
      // One entry per (position, move order): the catalog name wins; a chapter with the same order only fills `covered`.
      const id = `${key}|${other.uci.join(" ")}`, uncovered = uncoveredFor();
      const next: SharedPositionHit = {
        id, fen: end.fen, kind, found: { where: query.where, label: query.label, path: query.path, inChapter: query.inChapter }, route: { uci: [...query.route], san: end.san, initialFen: chapter.initialFen },
        routeOpening: opening ? `${opening.name} (${opening.eco})` : null, other, covered: covering ? covers(covering) : null, uncovered,
        preview: { fenBefore: other.initialFen, line: [...other.uci, ...(uncovered[0] ? [uncovered[0].uci] : [])], maxPlies: Math.min(24, other.uci.length + 2), label: `${other.name}${other.eco ? ` (${other.eco})` : ""} move order` },
      };
      const old = hits.get(id), rank = (hit: SharedPositionHit) => (hit.other.source === "catalog" ? 0 : 10) + priority[hit.found.where];
      if (!old || rank(next) < rank(old)) hits.set(id, next);
    };
    for (const arrival of catalog) {
      if (sameLine(arrival.path, query.route)) continue;
      const line = nameOf(arrival); if (!line) continue;
      const families = new Set(arrival.lines.map(item => family(item.name)));
      add(routeFamily && !families.has(routeFamily) ? "other-opening" : "move-order", { source: "catalog", eco: line.eco, name: line.name, uci: arrival.path, san: arrival.sans, initialFen: START_FEN });
    }
    for (const arrival of mine) {
      // The identical move order in another chapter is a duplicate, not a transposition (it still feeds `covered`).
      if (sameLine(arrival.path, query.route)) continue;
      // A same-titled chapter from the same start is a copy of this one (e.g. the other repertoire colour), not another opening.
      if (arrival.chapterId !== chapter.id && arrival.title === chapter.title && positionKey(arrival.initialFen) === positionKey(chapter.initialFen)) continue;
      add(arrival.chapterId === chapter.id ? "move-order" : "other-chapter", { source: "chapter", eco: null, name: arrival.title, uci: arrival.path, san: arrival.sans, initialFen: arrival.initialFen, chapterId: arrival.chapterId, studyId: arrival.studyId, chapterTitle: arrival.title, chapterPath: arrival.path });
    }
  }
  const sorted = [...hits.values()].sort((a, b) => kindRank[a.kind] - kindRank[b.kind] || Number(!!b.uncovered.length) - Number(!!a.uncovered.length) || priority[a.found.where] - priority[b.found.where] || a.other.uci.length - b.other.uci.length);
  return { hits: sorted.slice(0, limit), checked, truncated: sorted.length > limit };
}

export type GraftStatus = "transposition" | "engine" | "theory";
export interface GraftInput { mode: "both" | "order" | "continuations"; route: string[]; alt?: { fenBefore: string; uci: string[] } | undefined; continuations: string[] }
/** Tag every node that did not exist before `previous` with `status` (the normal delete-branch control removes them). */
function tagNew(tree: MoveTree, previous: MoveTree, status: GraftStatus): Chapter["children"] {
  const visit = (nodes: Chapter["children"], here: string[]): Chapter["children"] => nodes.map(node => { const path = [...here, node.uci]; return { ...node, ...(!nodeAt(previous, path) ? { prepStatus: status } : {}), children: visit(node.children, path) }; });
  return visit(tree.children, []);
}
/** Graft one full follow-up line (a "where it leads" branch) after `route`. Nothing is saved. */
export function graftLine(chapter: Chapter, route: readonly string[], line: readonly string[], status: GraftStatus): Chapter {
  let pos = Position.fromStrictFen(chapter.initialFen);
  const entries = [...route, ...line].map(uci => { const move = pos.legalMoves().find(item => item.uci === uci); if (!move) throw new AppError("illegal_move", "Branch line is not legal from this chapter's position"); pos = pos.play(uci); return { uci, san: move.san, fen: pos.fen() }; });
  if (!line.length) throw new AppError("bad_request", "Nothing to add");
  const tree = addLine({ children: chapter.children }, [], entries);
  return { ...chapter, children: tagNew(tree, chapter, status) };
}
/**
 * Pure graft: adds the alternative move order and/or the uncovered continuations as new variations tagged
 * `transposition`. Nothing is saved; the caller treats the result as an unsaved edit. Existing nodes are untouched,
 * so the normal delete-branch control undoes it.
 */
export function graftTransposition(chapter: Chapter, input: GraftInput): Chapter {
  const entriesFrom = (fen: string, moves: readonly string[]) => {
    let pos = Position.fromStrictFen(fen);
    return { entries: moves.map(uci => { const move = pos.legalMoves().find(item => item.uci === uci); if (!move) throw new AppError("illegal_move", "Transposition line is not legal from its start position"); pos = pos.play(uci); return { uci, san: move.san, fen: pos.fen() }; }), end: pos };
  };
  const route = entriesFrom(chapter.initialFen, input.route);
  let tree: MoveTree = { children: chapter.children };
  const wantsOrder = input.mode !== "continuations" && !!input.alt, wantsMoves = input.mode !== "order" && input.continuations.length > 0;
  if (!wantsOrder && !wantsMoves) throw new AppError("bad_request", "Nothing to add: this position has no alternative order or uncovered continuations");
  const targets: string[][] = [];
  if (wantsOrder) {
    const alt = input.alt!;
    if (positionKey(alt.fenBefore) !== positionKey(chapter.initialFen)) throw new AppError("bad_request", "The alternative move order starts from a different position than this chapter");
    const walked = entriesFrom(alt.fenBefore, alt.uci);
    if (positionKey(walked.end.fen()) !== positionKey(route.end.fen())) throw new AppError("bad_request", "The alternative order does not reach the shared position");
    tree = addLine(tree, [], walked.entries); targets.push(alt.uci);
  }
  if (wantsMoves) { tree = addLine(tree, [], route.entries); targets.push(input.route); }
  const shared = route.end;
  for (const target of targets) for (const uci of input.continuations.filter(() => wantsMoves)) {
    const move = shared.legalMoves().find(item => item.uci === uci); if (!move) throw new AppError("illegal_move", `Continuation ${uci} is not legal at the shared position`);
    tree = addLine(tree, target, [{ uci, san: move.san, fen: shared.play(uci).fen() }]);
  }
  return { ...chapter, children: tagNew(tree, chapter, "transposition") };
}
