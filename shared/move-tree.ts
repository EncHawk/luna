// Pure move-tree helpers shared by the server PGN importer and the web store. No chess rules live
// here: moves, SAN and FENs always come from the server's Position wrapper.
import { shapesPgn, type PrepShape } from "./prep";
import { START_FEN } from "./constants";
import type { HistoryEntry, MoveNode } from "./types";

export interface MoveTree { children: MoveNode[]; rootComment?: string; rootShapes?: PrepShape[] }
export const EMPTY_TREE: MoveTree = { children: [] };
/** Deterministic node id: the uci path from the root. Stable across reloads, imports and re-ordering. */
export const nodeId = (path: readonly string[]) => path.join(".");

/** Standard move-quality NAGs. Only one of these applies to a move at a time. */
export const MOVE_NAGS = [1, 2, 3, 4, 5, 6] as const;
const GLYPHS: Record<number, string> = { 1: "!", 2: "?", 3: "!!", 4: "??", 5: "!?", 6: "?!" };
export const nagGlyph = (nag: number) => GLYPHS[nag] ?? `$${nag}`;
export const NAG_NAMES: Record<number, string> = { 1: "Good move", 2: "Mistake", 3: "Brilliant move", 4: "Blunder", 5: "Interesting move", 6: "Dubious move" };

export function nodeAt(tree: MoveTree, path: readonly string[]): MoveNode | null {
  let children = tree.children, node: MoveNode | null = null;
  for (const uci of path) { node = children.find(child => child.uci === uci) ?? null; if (!node) return null; children = node.children; }
  return node;
}
/** The main continuation (children[0] chain) after `path`, as uci moves. */
export function mainContinuation(tree: MoveTree, path: readonly string[]): string[] {
  const out: string[] = [];
  let children = path.length ? nodeAt(tree, path)?.children ?? [] : tree.children;
  while (children[0]) { out.push(children[0].uci); children = children[0].children; }
  return out;
}
/** History entries along a line of uci moves; stops at the first move missing from the tree. */
export function lineEntries(tree: MoveTree, line: readonly string[]): HistoryEntry[] {
  const out: HistoryEntry[] = [];
  let children = tree.children;
  for (const uci of line) {
    const node = children.find(child => child.uci === uci); if (!node) break;
    out.push({ uci: node.uci, san: node.san, fen: node.fen }); children = node.children;
  }
  return out;
}
/** Is every step of `path` the main continuation? */
export function isMainline(tree: MoveTree, path: readonly string[]): boolean {
  let children = tree.children;
  for (const uci of path) { if (children[0]?.uci !== uci) return false; children = children[0].children; }
  return true;
}

function updateChildren(children: MoveNode[], path: readonly string[], change: (siblings: MoveNode[], index: number) => MoveNode[]): MoveNode[] {
  const index = children.findIndex(child => child.uci === path[0]);
  if (index < 0) return children;
  if (path.length === 1) return change(children, index);
  return children.map((child, i) => i === index ? { ...child, children: updateChildren(child.children, path.slice(1), change) } : child);
}
function updateNode(tree: MoveTree, path: readonly string[], change: (node: MoveNode) => MoveNode): MoveTree {
  if (!path.length) return tree;
  return { children: updateChildren(tree.children, path, (siblings, i) => siblings.map((node, k) => k === i ? change(node) : node)) };
}

/** Adds the moves after `parentPath`, reusing existing nodes; new moves become side lines (the main line never changes). */
export function addLine(tree: MoveTree, parentPath: readonly string[], entries: readonly HistoryEntry[]): MoveTree {
  const graft = (children: MoveNode[], prefix: string[], rest: readonly HistoryEntry[]): MoveNode[] => {
    const [entry, ...tail] = rest;
    if (!entry) return children;
    const path = [...prefix, entry.uci], index = children.findIndex(child => child.uci === entry.uci);
    if (index >= 0) return children.map((child, i) => i === index ? { ...child, children: graft(child.children, path, tail) } : child);
    return [...children, { id: nodeId(path), uci: entry.uci, san: entry.san, fen: entry.fen, children: graft([], path, tail) }];
  };
  if (!parentPath.length) return { children: graft(tree.children, [], entries) };
  if (!nodeAt(tree, parentPath)) return tree;
  return updateNode(tree, parentPath, node => ({ ...node, children: graft(node.children, [...parentPath], entries) }));
}
export function setComment(tree: MoveTree, path: readonly string[], text: string): MoveTree {
  const comment = text.trim();
  return updateNode(tree, path, ({ comment: _old, ...node }) => comment ? { ...node, comment } : node);
}
export function adoptPath(tree: MoveTree, path: readonly string[]): MoveTree {
  let result = tree; for (let i = 1; i <= path.length; i++) result = updateNode(result, path.slice(0, i), node => ({ ...node, prepStatus: "repertoire" })); return result;
}
export function setNodeShapes(tree: MoveTree, path: readonly string[], shapes: PrepShape[]): MoveTree {
  return updateNode(tree, path, node => ({ ...node, shapes }));
}
/** Toggles a NAG; move-quality NAGs (1–6) replace each other. */
export function toggleNag(tree: MoveTree, path: readonly string[], nag: number): MoveTree {
  return updateNode(tree, path, ({ nags: current = [], ...node }) => {
    const quality = (n: number) => n >= 1 && n <= 6;
    const nags = current.includes(nag) ? current.filter(n => n !== nag) : [...current.filter(n => !(quality(nag) && quality(n))), nag].sort((a, b) => a - b);
    return nags.length ? { ...node, nags } : node;
  });
}
export function deleteNode(tree: MoveTree, path: readonly string[]): MoveTree {
  if (!path.length) return tree;
  return { children: updateChildren(tree.children, path, (siblings, i) => siblings.filter((_, k) => k !== i)) };
}
/** Moves the deepest side-line step on `path` one level toward the main line (first sibling). */
export function promoteNode(tree: MoveTree, path: readonly string[]): MoveTree {
  let children = tree.children, deepest = -1;
  path.forEach((uci, depth) => { const i = children.findIndex(child => child.uci === uci); if (i > 0) deepest = depth; children = children[i]?.children ?? []; });
  if (deepest < 0) return tree;
  return { children: updateChildren(tree.children, path.slice(0, deepest + 1), (siblings, i) => [siblings[i]!, ...siblings.filter((_, k) => k !== i)]) };
}

/** Plies played before `fen` (from its side to move and fullmove number). */
export function startPly(fen: string): number {
  const fields = fen.trim().split(/\s+/), full = Math.max(1, Number(fields[5]) || 1);
  return (full - 1) * 2 + (fields[1] === "b" ? 1 : 0);
}
/** Move number and colour for the move reaching `depth` plies after the start position. */
export function moveNumber(initialFen: string, depth: number): { number: number; white: boolean } {
  const absolute = startPly(initialFen) + depth;
  return { number: Math.ceil(absolute / 2), white: absolute % 2 === 1 };
}

const escapeHeader = (value: string) => value.replace(/\\/g, "\\\\").replace(/"/g, '\\"');
const cleanComment = (text: string) => text.replace(/[{}]/g, "").replace(/\s+/g, " ").trim();
/** Serialises the tree as standard PGN with variations, comments and NAGs (`$n`). */
export function treeToPgn(tree: MoveTree, initialFen: string, headers: Record<string, string> = {}): string {
  const result = headers.Result ?? "*";
  const tags: [string, string][] = [["Event", headers.Event ?? "Talking Stockfish analysis"], ["Site", headers.Site ?? "?"], ["Date", headers.Date ?? "????.??.??"],
    ["Round", headers.Round ?? "?"], ["White", headers.White ?? "?"], ["Black", headers.Black ?? "?"], ["Result", result]];
  const seen = new Set(tags.map(([key]) => key).concat(["SetUp", "FEN"]));
  for (const [key, value] of Object.entries(headers)) if (!seen.has(key) && /^[A-Za-z0-9_]+$/.test(key)) tags.push([key, value]);
  if (initialFen !== START_FEN) tags.push(["SetUp", "1"], ["FEN", initialFen]);
  const tokens: string[] = [];
  const rootComment = [cleanComment(tree.rootComment ?? ""), shapesPgn(tree.rootShapes)].filter(Boolean).join(" ");
  if (rootComment) tokens.push(`{ ${rootComment} }`);
  const sequence = (nodes: MoveNode[], depth: number, numbered: boolean) => {
    let force = numbered;
    while (nodes[0]) {
      const main = nodes[0], { number, white } = moveNumber(initialFen, depth + 1);
      tokens.push(`${white ? `${number}. ` : force ? `${number}... ` : ""}${main.san}${(main.nags ?? []).map(n => ` $${n}`).join("")}`);
      force = false;
      const comment = [cleanComment(main.comment ?? ""), shapesPgn(main.shapes), main.prepStatus ? `[%prep ${main.prepStatus}]` : ""].filter(Boolean).join(" ");
      if (comment) { tokens.push(`{ ${comment} }`); force = true; }
      for (const alt of nodes.slice(1)) { tokens.push("("); sequence([alt], depth, true); tokens.push(")"); force = true; }
      nodes = main.children; depth++;
    }
  };
  sequence(tree.children, 0, true);
  tokens.push(result);
  // Wrap movetext near 80 columns; parentheses hug their neighbours.
  const lines: string[] = []; let current = "";
  for (const token of tokens) {
    const glue = !current || current.endsWith("(") || token === ")" ? "" : " ";
    if (current && (current + glue + token).length > 80) { lines.push(current); current = token; } else current += glue + token;
  }
  if (current) lines.push(current);
  return `${tags.map(([key, value]) => `[${key} "${escapeHeader(value)}"]`).join("\n")}\n\n${lines.join("\n")}\n`;
}
