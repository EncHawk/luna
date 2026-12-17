// Move-list render model for the analysis tree (Lichess-style). MoveList renders these rows verbatim:
// "moves" rows form the two-column main-line table; a "variations" row spans both columns and holds
// comments and side lines in order. Each side line's tokens already include its "(" and ")".
import { moveNumber, nagGlyph, type MoveTree } from "../../shared/move-tree";
import type { MoveNode } from "../../shared/types";
export * from "../../shared/move-tree";

/** One move. `path` is the uci path to pass to goToNode; `ply` is its depth from the start position (1-based). */
export interface Cell { number?: number; color?: "w" | "b"; path: string[]; san: string; ply: number; current: boolean; onPath: boolean; nags: string[]; hasComment: boolean }
export type Token =
  | { kind: "move"; cell: Cell; label?: string }
  | { kind: "open" } | { kind: "close" }
  | { kind: "comment"; text: string; path: string[] };
export type Row =
  | { kind: "moves"; number: number; white: Cell | null; black: Cell | null }
  | { kind: "variations"; lines: Token[][] };

const startsWith = (path: readonly string[], prefix: readonly string[]) => prefix.length <= path.length && prefix.every((uci, i) => path[i] === uci);
function cell(node: MoveNode, path: string[], current: readonly string[], initialFen: string): Cell {
  const move = moveNumber(initialFen, path.length);
  return { number: move.number, color: move.white ? "w" : "b", path, san: node.san, ply: path.length, current: path.length === current.length && startsWith(current, path), onPath: startsWith(current, path),
    nags: (node.nags ?? []).map(nagGlyph), hasComment: !!node.comment };
}

/** Tokens for a sequence starting at nodes[0] (later siblings become nested side lines). */
function sequence(nodes: MoveNode[], parent: string[], current: readonly string[], initialFen: string, out: Token[]) {
  let force = true;
  while (nodes[0]) {
    const main = nodes[0], path = [...parent, main.uci], { number, white } = moveNumber(initialFen, path.length);
    out.push({ kind: "move", cell: cell(main, path, current, initialFen), ...(white ? { label: `${number}.` } : force ? { label: `${number}...` } : {}) });
    force = false;
    if (main.comment) { out.push({ kind: "comment", text: main.comment, path }); force = true; }
    for (const alt of nodes.slice(1)) { out.push({ kind: "open" }); sequence([alt], parent, current, initialFen, out); out.push({ kind: "close" }); force = true; }
    nodes = main.children; parent = path;
  }
}

export function moveListModel(tree: MoveTree, current: readonly string[], initialFen: string): Row[] {
  const rows: Row[] = [];
  let nodes = tree.children, parent: string[] = [], open: Extract<Row, { kind: "moves" }> | null = null;
  while (nodes[0]) {
    const main = nodes[0], path = [...parent, main.uci], { number, white } = moveNumber(initialFen, path.length), here = cell(main, path, current, initialFen);
    if (white) { open = { kind: "moves", number, white: here, black: null }; rows.push(open); }
    else if (open && open.number === number && !open.black) { open.black = here; open = null; }
    else { rows.push({ kind: "moves", number, white: null, black: here }); open = null; }
    const lines: Token[][] = [];
    if (main.comment) lines.push([{ kind: "comment", text: main.comment, path }]);
    for (const alt of nodes.slice(1)) { const line: Token[] = [{ kind: "open" }]; sequence([alt], parent, current, initialFen, line); line.push({ kind: "close" }); lines.push(line); }
    if (lines.length) { rows.push({ kind: "variations", lines }); open = null; }
    nodes = main.children; parent = path;
  }
  return rows;
}
