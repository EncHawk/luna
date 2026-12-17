import { Position } from "../../server/chess/position";
import { hash } from "../core";

/** Lichess puzzle database rows (CC0): https://database.lichess.org/#puzzles */
export const PHASES = ["opening", "middlegame", "endgame"] as const;
export type Phase = typeof PHASES[number];
export interface Puzzle {
  id: string;
  /** Position before the opponent's setup move; the puzzle starts after moves[0]. */
  fenBefore: string;
  moves: string[];
  rating: number;
  popularity: number;
  plays: number;
  themes: string[];
  phase: Phase;
}
export interface PuzzlePosition {
  puzzle: Puzzle;
  /** The position the learner sees: after the opponent's setup move. */
  fen: string;
  lastMove: { fenBefore: string; uci: string };
  /** Puzzle answer (metadata only; never shown to the teacher or the student). */
  solution: string[];
}

const HEADER = "PuzzleId,FEN,Moves,Rating,RatingDeviation,Popularity,NbPlays,Themes";
/** Parses the CSV, skipping malformed or truncated rows (a partial download ends mid-row). */
export function parsePuzzleCsv(text: string): { puzzles: Puzzle[]; skipped: number } {
  const lines = text.split(/\r?\n/);
  if (!lines[0]?.startsWith(HEADER)) throw new Error("Not a Lichess puzzle CSV (unexpected header)");
  const puzzles: Puzzle[] = [];
  let skipped = 0;
  for (const line of lines.slice(1)) {
    if (!line.trim()) continue;
    const [id, fen, moves, rating, , popularity, plays, themes] = line.split(",");
    const phase = themes?.split(" ").find((t): t is Phase => (PHASES as readonly string[]).includes(t));
    const parsed = { rating: Number(rating), popularity: Number(popularity), plays: Number(plays) };
    if (!id || !fen || !moves || !phase || !Object.values(parsed).every(Number.isFinite) || !/^([a-h][1-8]){2}[qrbn]?( ([a-h][1-8]){2}[qrbn]?)+$/.test(moves)) { skipped++; continue; }
    puzzles.push({ id, fenBefore: fen, moves: moves.split(" "), ...parsed, themes: themes!.split(" ").sort(), phase });
  }
  return { puzzles, skipped };
}

/** Plays the opponent's setup move; returns undefined when the row's moves are not legal. */
export function puzzlePosition(puzzle: Puzzle): PuzzlePosition | undefined {
  try {
    const before = Position.fromStrictFen(puzzle.fenBefore), after = before.play(puzzle.moves[0]!);
    let p = after;
    for (const uci of puzzle.moves.slice(1)) p = p.play(uci);
    if (!after.legalMoves().length) return undefined;
    return { puzzle, fen: after.fen(), lastMove: { fenBefore: before.fen(), uci: puzzle.moves[0]! }, solution: puzzle.moves.slice(1) };
  } catch { return undefined; }
}

/** Lichess theme tags for the fundamental ideas every Insights model must have seen. */
export const FUNDAMENTAL_THEMES = [
  // Tactics
  "fork", "pin", "skewer", "discoveredAttack", "discoveredCheck", "doubleCheck", "attraction", "deflection", "clearance",
  "interference", "intermezzo", "xRayAttack", "capturingDefender", "trappedPiece", "hangingPiece", "sacrifice", "quietMove",
  "defensiveMove", "zugzwang", "advancedPawn", "promotion", "underPromotion", "enPassant", "exposedKing", "kingsideAttack",
  "queensideAttack", "attackingF2F7",
  // Mating patterns
  "mateIn1", "mateIn2", "mateIn3", "backRankMate", "smotheredMate", "anastasiaMate", "arabianMate", "bodenMate", "hookMate",
  "dovetailMate", "doubleBishopMate", "epauletteMate", "operaMate", "pillsburysMate",
  // Endgames
  "rookEndgame", "pawnEndgame", "bishopEndgame", "knightEndgame", "queenEndgame", "queenRookEndgame",
] as const;
export interface ThemeOptions { themes: readonly string[]; perTheme: number; seed: string; minPopularity: number; minPlays: number; exclude: Set<string> }
/**
 * Deterministic theme quotas, rarest theme first, at any puzzle difficulty. A pick counts toward
 * every theme it carries, so common themes fill up as a side effect. Themes with too few usable
 * puzzles take all of them and are reported, not silently dropped.
 */
export function sampleByTheme(puzzles: Puzzle[], o: ThemeOptions): { chosen: PuzzlePosition[]; counts: Record<string, number>; short: Record<string, number> } {
  const usable = puzzles.filter(p => !o.exclude.has(p.id) && p.popularity >= o.minPopularity && p.plays >= o.minPlays)
    .map(p => ({ p, key: hash(`${o.seed}:theme:${p.id}`) })).sort((a, b) => a.key.localeCompare(b.key)).map(x => x.p);
  const available = new Map(o.themes.map(t => [t, usable.filter(p => p.themes.includes(t)).length]));
  const counts = new Map(o.themes.map(t => [t, 0])), taken = new Set<string>(), chosen: PuzzlePosition[] = [];
  for (const theme of [...o.themes].sort((a, b) => available.get(a)! - available.get(b)! || a.localeCompare(b))) {
    for (const p of usable) {
      if (counts.get(theme)! >= o.perTheme) break;
      if (taken.has(p.id) || !p.themes.includes(theme)) continue;
      const position = puzzlePosition(p);
      if (!position) continue;
      taken.add(p.id); chosen.push(position);
      for (const t of p.themes) if (counts.has(t)) counts.set(t, counts.get(t)! + 1);
    }
  }
  const short = Object.fromEntries([...counts].filter(([, n]) => n < o.perTheme));
  return { chosen, counts: Object.fromEntries(counts), short };
}

export interface SampleOptions { perPhase: number; seed: string; minPopularity: number; minPlays: number }
/** Deterministic, stratified sample: the same CSV and seed always give the same puzzles. */
export function samplePuzzles(puzzles: Puzzle[], options: SampleOptions): PuzzlePosition[] {
  const chosen: PuzzlePosition[] = [];
  for (const phase of PHASES) {
    const pool = puzzles.filter(p => p.phase === phase && p.popularity >= options.minPopularity && p.plays >= options.minPlays)
      .map(p => ({ p, key: hash(`${options.seed}:${p.id}`) })).sort((a, b) => a.key.localeCompare(b.key));
    let taken = 0;
    for (const { p } of pool) {
      if (taken >= options.perPhase) break;
      const position = puzzlePosition(p);
      if (position) { chosen.push(position); taken++; }
    }
    if (taken < options.perPhase) throw new Error(`Only ${taken} usable ${phase} puzzles (wanted ${options.perPhase}); relax filters or use more of the CSV`);
  }
  return chosen;
}
