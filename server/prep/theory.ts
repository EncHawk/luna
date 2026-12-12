import { readFileSync, statSync } from "node:fs";
import { openingTree, type OpeningLine, type OpeningNode } from "../../shared/openings";
import { START_FEN } from "../../shared/constants";
import { prepFen } from "../../shared/prep";
import { Position } from "../chess/position";
import { parseOpeningLines } from "../chess/openings";
/** One way the catalog reaches a position: its move order plus every named line that runs through it. */
export interface CatalogArrival { path: string[]; sans: string[]; lines: OpeningLine[]; ending: OpeningLine[] }
export class Theory {
  /** Position key -> every distinct catalog move order reaching it (used for transposition detection). */
  readonly arrivals = new Map<string, CatalogArrival[]>();
  readonly positions = new Map<string, { names: { eco: string; name: string }[]; moves: Map<string, { uci: string; san: string; names: string[] }> }>();
  constructor(readonly lines: OpeningLine[]) {
    const visit = (node: OpeningNode, pos: Position, ply: number, path: string[], sans: string[]) => {
      const key = prepFen(pos.fen()), entry: { names: { eco: string; name: string }[]; moves: Map<string, { uci: string; san: string; names: string[] }> } = this.positions.get(key) ?? { names: [], moves: new Map() };
      for (const line of node.lines.filter(line => line.uci.length === ply)) if (!entry.names.some(n => n.name === line.name)) entry.names.push({ eco: line.eco, name: line.name });
      for (const child of node.children.values()) { const existing = entry.moves.get(child.uci); const names = [...new Set([...(existing?.names ?? []), ...child.lines.map(line => line.name)])]; entry.moves.set(child.uci, { uci: child.uci, san: child.san, names }); }
      this.positions.set(key, entry);
      if (ply > 0) { const list = this.arrivals.get(key) ?? []; list.push({ path, sans, lines: node.lines, ending: node.lines.filter(line => line.uci.length === ply) }); this.arrivals.set(key, list); }
      for (const child of node.children.values()) visit(child, pos.play(child.uci), ply + 1, [...path, child.uci], [...sans, child.san]);
    };
    visit(openingTree(lines), Position.fromStrictFen(START_FEN), 0, [], []);
  }
  at(fen: string) { const value = this.positions.get(prepFen(fen)); return { known: !!value, names: value?.names ?? [], moves: [...(value?.moves.values() ?? [])].map(move => ({ ...move, names: move.names.slice(0, 5) })) }; }
  contains(fen: string, uci: string) { return this.positions.get(prepFen(fen))?.moves.has(uci) ?? false; }
}
let loaded: { path: string; mtime: number; theory: Theory } | undefined;
export function loadTheory(path: string) {
  const mtime = statSync(path).mtimeMs;
  if (!loaded || loaded.path !== path || loaded.mtime !== mtime) loaded = { path, mtime, theory: new Theory(parseOpeningLines(readFileSync(path, "utf8"))) };
  return loaded.theory;
}
