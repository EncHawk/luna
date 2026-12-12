import { Database } from "bun:sqlite";
import { parsePgnText } from "../server/chess/pgn";
import { Position } from "../server/chess/position";
import type { ExplainRequest, Game } from "../shared/types";
import corpus from "../tests/fixtures/narration-cases.json";
import { fenKey, hash } from "./core";
export interface SourcePosition { source: string; family?: string; sourceKind?: "repo_opening"|"repo_pv"|"authored_fixture"; fen: string; move?: string; lastMove?: { fenBefore: string; uci: string } }
export const benchmarks: (SourcePosition & { id: string; type: ExplainRequest["type"] })[] = [
  { id: "rd2", source: "benchmark", fen: "4k3/8/8/3q4/8/8/8/3RK3 w - - 0 1", move: "d1d2", type: "why_mistake" },
  { id: "pin", source: "benchmark", fen: "4r1k1/8/8/8/8/8/4N3/4K3 w - - 0 1", type: "why_best" },
  { id: "fork", source: "benchmark", fen: "4k3/1q3r2/8/8/2N5/8/8/4K3 w - - 0 1", move: "c4d6", type: "why_good" },
];
export function fromOpenings(tsv: string): SourcePosition[] {
  return tsv.trim().split(/\r?\n/).slice(1).flatMap((row, i) => {
    const [eco, , pgn] = row.split("\t");
    if (!pgn) throw new Error(`Missing opening PGN on row ${i + 2}`);
    return parsePgnText(pgn)[0]!.plies.map((p, j, plies) => ({ source: `cc0-opening:${eco}:${i}`, family:`opening:${eco}`, sourceKind:"repo_opening" as const, fen: p.fenBefore, move: p.uci, ...(j ? { lastMove: { fenBefore: plies[j-1]!.fenBefore, uci: plies[j-1]!.uci } } : {}) }));
  });
}
export function fromGames(path: string): SourcePosition[] {
  // Explicit opt-in only. Never open/migrate/write the app's live database.
  const db = new Database(path, { readonly: true });
  try {
    return db.query<{ game_json: string }, []>("SELECT game_json FROM games ORDER BY id").all().flatMap(row => {
      const game = JSON.parse(row.game_json) as Game;
      // Exclude names, ratings, comments and headers from all dataset records.
      return game.plies.map((p, j, plies) => ({ source: "imported-game", fen: p.fenBefore, move: p.uci, ...(j ? { lastMove: { fenBefore: plies[j-1]!.fenBefore, uci: plies[j-1]!.uci } } : {}) }));
    });
  } finally { db.close(); }
}
export function choosePositions(openings: SourcePosition[], games: SourcePosition[], seed: string, limit: number, includeFixtures=true): SourcePosition[] {
  const reserved = new Set(benchmarks.map(c => fenKey(c.fen)));
  const unique = new Map<string, SourcePosition>();
  const fixtures = corpus.map(c => ({ source: `fixture:${c.id}`, fen: c.fen, ...("move" in c ? { move: c.move } : {}) }));
  for (const item of [...(includeFixtures?fixtures:[]), ...games, ...openings]) {
    const p = Position.fromStrictFen(item.fen), key = fenKey(p.fen());
    if (reserved.has(key) || unique.has(key) || !p.legalMoves().length) continue;
    if (item.move) p.play(item.move);
    unique.set(key, { ...item, fen: p.fen() });
  }
  return [...unique.values()].sort((a, b) => {
    // Include fixtures first, then a seeded sample rather than all A00 openings.
    const first = Number(!a.source.startsWith("fixture:")) - Number(!b.source.startsWith("fixture:"));
    return first || hash(seed + fenKey(a.fen)).localeCompare(hash(seed + fenKey(b.fen)));
  }).slice(0, limit);
}
