import { existsSync, readFileSync, statSync } from "node:fs";
import type { OpeningLine } from "../../shared/openings";
import { START_FEN } from "../../shared/constants";
import { Position } from "./position";

/**
 * Optional opening names from a local TSV with an `eco<TAB>name<TAB>pgn` header (the layout of the
 * CC0 chess-openings dataset). Nothing is downloaded: without the file, lookups report unavailable.
 */
export interface Opening { eco: string; name: string }
const key = (fen: string) => fen.split(" ").slice(0, 4).join(" ");
const plain = (san: string) => san.replace(/[+#!?]+$/g, "");
let cache: { path: string; mtimeMs: number; table: Map<string, Opening> } | null = null;

export function parseOpenings(tsv: string): Map<string, Opening> {
  const table = new Map<string, Opening>();
  const [header, ...rows] = tsv.split(/\r?\n/);
  const columns = (header ?? "").split("\t").map(c => c.trim().toLowerCase());
  const eco = columns.indexOf("eco"), name = columns.indexOf("name"), pgn = columns.indexOf("pgn");
  if (eco < 0 || name < 0 || pgn < 0) return table;
  for (const row of rows) {
    const fields = row.split("\t");
    if (!fields[pgn]) continue;
    let position = Position.fromStrictFen(START_FEN), ok = true;
    for (const token of fields[pgn].split(/\s+/)) {
      const san = token.replace(/^\d+\.+/, ""); // "1.", "1.e4" and "1...e5" all lose their move number
      if (!san) continue;
      const move = position.legalMoves().find(m => plain(m.san) === plain(san));
      if (!move) { ok = false; break; }
      position = position.play(move.uci);
    }
    // The first entry for a position wins, matching the dataset's ECO ordering.
    if (ok && !table.has(key(position.fen()))) table.set(key(position.fen()), { eco: fields[eco]!.trim(), name: fields[name]!.trim() });
  }
  return table;
}
/** Loads (and reloads on change) the table at `path`; null when the file is absent. */
export function openingTable(path: string): Map<string, Opening> | null {
  if (!existsSync(path)) { cache = null; return null; }
  const { mtimeMs } = statSync(path);
  if (cache?.path !== path || cache.mtimeMs !== mtimeMs) cache = { path, mtimeMs, table: parseOpenings(readFileSync(path, "utf8")) };
  return cache.table;
}
/** The deepest named position along a line of FENs (index = plies from the line's start). */
export function deepestOpening(table: Map<string, Opening>, fens: readonly string[]): (Opening & { ply: number }) | null {
  for (let ply = fens.length - 1; ply >= 0; ply--) { const hit = table.get(key(fens[ply]!)); if (hit) return { ...hit, ply }; }
  return null;
}

/** Validated named lines, shared prefixes replayed only once. IDs follow the source row order. */
export function parseOpeningLines(tsv: string): OpeningLine[] {
  const [header, ...rows] = tsv.split(/\r?\n/), columns = (header ?? "").split("\t");
  const eco = columns.indexOf("eco"), name = columns.indexOf("name"), pgn = columns.indexOf("pgn");
  if (eco < 0 || name < 0 || pgn < 0) return [];
  const prefixes = new Map<string, Position>([["", Position.fromStrictFen(START_FEN)]]);
  const result: OpeningLine[] = [];
  rows.forEach((row, index) => {
    const fields = row.split("\t");
    if (!fields[pgn] || !fields[name] || !/^[A-E]\d{2}$/.test(fields[eco] ?? "")) return;
    let pos = prefixes.get("")!, prefix = "";
    const uci: string[] = [], sans: string[] = [];
    for (const token of fields[pgn]!.split(/\s+/)) {
      const san = token.replace(/^\d+\.+/, ""); if (!san) continue;
      const next = `${prefix} ${san}`, cached = prefixes.get(next);
      if (cached) {
        // SAN still comes from a legal move; the transition was checked on first encounter.
        const move = pos.legalMoves().find(m => plain(m.san) === plain(san));
        if (!move) return;
        uci.push(move.uci); sans.push(move.san); pos = cached;
      } else {
        const move = pos.legalMoves().find(m => plain(m.san) === plain(san)); if (!move) return;
        uci.push(move.uci); sans.push(move.san); pos = pos.play(move.uci); prefixes.set(next, pos);
      }
      prefix = next;
    }
    if (uci.length) result.push({ id: String(index), eco: fields[eco]!, name: fields[name]!, uci, sans });
  });
  return result;
}
