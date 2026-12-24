import { START_FEN } from "../../shared/constants";
import { addLine, setComment, type MoveTree } from "../../shared/move-tree";
import type { OpeningLine } from "../../shared/openings";
import type { Chapter, OpeningStarter } from "../../shared/prep";
import { Position } from "../chess/position";

export const CURATED_OPENINGS: [string, RegExp][] = [
  ["Ruy Lopez", /^Ruy Lopez/], ["Italian", /^Italian Game/], ["Scotch", /^Scotch Game/],
  ["Sicilian Najdorf", /^Sicilian Defense: Najdorf/], ["Sicilian Dragon", /^Sicilian Defense: Dragon/],
  ["Sicilian Sveshnikov", /^Sicilian Defense: Lasker-Pelikan.*Sveshnikov/], ["Sicilian Taimanov", /^Sicilian Defense: Taimanov/],
  ["French", /^French Defense/], ["Caro-Kann", /^Caro-Kann Defense/], ["Scandinavian", /^Scandinavian Defense/], ["Pirc", /^Pirc Defense/],
  ["Queen's Gambit Declined", /^Queen's Gambit Declined/], ["Queen's Gambit Accepted", /^Queen's Gambit Accepted/],
  ["Slav", /^Slav Defense/], ["Semi-Slav", /^Semi-Slav Defense/], ["Nimzo-Indian", /^Nimzo-Indian Defense/],
  ["Queen's Indian", /^Queen's Indian Defense/], ["King's Indian", /^King's Indian Defense/], ["Grünfeld", /^Grünfeld Defense/],
  ["Benoni", /^(?:Modern Benoni|Benoni Defense)/], ["Dutch", /^Dutch Defense/],
  ["London", /^(?:London System|Queen's Pawn Game:.*London|Indian Defense: London)/], ["Catalan", /^Catalan Opening/],
  ["English", /^English Opening/], ["Réti", /^Réti Opening/], ["Petrov", /^(?:Russian Game|Russian Defense|Petrov)/], ["Vienna", /^Vienna Game/], ["King's Indian Attack", /^King's Indian Attack/],
];
export function chapterFromLines(studyId: string, title: string, lines: OpeningLine[], repertoire: Chapter["repertoire"]): Omit<Chapter, "id" | "revision"> {
  let tree: MoveTree = { children: [] };
  for (const line of lines) {
    let pos = Position.fromStrictFen(START_FEN);
    const entries = line.uci.map((uci, index) => { pos = pos.play(uci); return { uci, san: line.sans[index]!, fen: pos.fen() }; });
    tree = addLine(tree, [], entries); tree = setComment(tree, line.uci, `CC0 theory: ${line.eco} ${line.name}.`);
  }
  return { studyId, title, repertoire, initialFen: START_FEN, headers: { Opening: title, Source: "lichess-org/chess-openings CC0" }, rootComment: "Curated mainstream opening family; no frequency statistics. Explore explicitly from a book endpoint to discover engine continuations.", rootShapes: [], children: tree.children };
}
// Practical tabiyas first, then a small set of named alternatives in the same family.
const practical = (lines: OpeningLine[]) => [...lines].sort((a, b) => Number(a.uci.length < 12 || a.uci.length > 24) - Number(b.uci.length < 12 || b.uci.length > 24) || Math.abs(a.uci.length - 14) - Math.abs(b.uci.length - 14) || a.name.localeCompare(b.name)).slice(0, 8);
function family(lines: OpeningLine[], label: string, pattern: RegExp) {
  const found = lines.filter(line => pattern.test(line.name));
  if (!found.length) throw new Error(`Committed opening data missing curated family: ${label}`);
  return found;
}
export function curatedSeeds(lines: OpeningLine[], color: "w" | "b") {
  const studyId = `prep-seed-${color}`;
  return CURATED_OPENINGS.map(([label, pattern], index) => ({ id: `${studyId}-${index}`, chapter: chapterFromLines(studyId, label, practical(family(lines, label, pattern)), color) }));
}
const BLACK_DEFENCES = new Set(["Sicilian Najdorf", "Sicilian Dragon", "Sicilian Sveshnikov", "Sicilian Taimanov", "French", "Caro-Kann", "Scandinavian", "Pirc", "Queen's Gambit Declined", "Queen's Gambit Accepted", "Slav", "Semi-Slav", "Nimzo-Indian", "Queen's Indian", "King's Indian", "Grünfeld", "Benoni", "Dutch", "Petrov"]);
const STARTER_PLIES = 6;
// The dataset has no play frequencies, so counting named lines picks a sideline for these.
const MAIN_STARTS: Record<string, string> = { "Caro-Kann": "e4 c6 d4 d5 Nc3 dxe4", Scandinavian: "e4 d5 exd5 Qxd5 Nc3 Qa5", London: "d4 d5 Nf3 Nf6 Bf4", "Réti": "Nf3 d5 c4" };
/** The family's main first six plies, and the lines that go through them. */
function mainStart(candidates: OpeningLine[], label: string) {
  const known = MAIN_STARTS[label], pinned = known ? candidates.filter(line => `${line.sans.join(" ")} `.startsWith(`${known} `)) : [];
  if (pinned.length) candidates = pinned;
  let through = candidates.filter(line => line.uci.length >= STARTER_PLIES);
  if (!through.length) through = candidates;
  for (let ply = 0; ply < STARTER_PLIES; ply++) {
    const counts = new Map<string, number>();
    for (const line of through) if (line.uci[ply]) counts.set(line.uci[ply]!, (counts.get(line.uci[ply]!) ?? 0) + 1);
    const next = [...counts].sort((a, b) => b[1] - a[1])[0]?.[0];
    if (next) through = through.filter(line => line.uci[ply] === next);
  }
  return through;
}
export function openingStarters(lines: OpeningLine[]): OpeningStarter[] {
  return CURATED_OPENINGS.map(([label, pattern]) => {
    const line = mainStart(family(lines, label, pattern), label)[0]!, uci = line.uci.slice(0, STARTER_PLIES);
    let pos = Position.fromStrictFen(START_FEN); for (const move of uci) pos = pos.play(move);
    return { label, side: BLACK_DEFENCES.has(label) ? "b" : "w", uci, sans: line.sans.slice(0, STARTER_PLIES), board: pos.view().board };
  });
}
/** The one chapter for a picked card; its main line runs through the card's moves. */
export function starterSeed(lines: OpeningLine[], label: string) {
  const index = CURATED_OPENINGS.findIndex(([name]) => name === label);
  if (index < 0) return null;
  const color = BLACK_DEFENCES.has(label) ? "b" : "w", studyId = `prep-seed-${color}`;
  const through = mainStart(family(lines, label, CURATED_OPENINGS[index]![1]), label);
  return { id: `${studyId}-${index}`, studyId, color, moves: { uci: through[0]!.uci.slice(0, STARTER_PLIES), sans: through[0]!.sans.slice(0, STARTER_PLIES) }, chapter: chapterFromLines(studyId, label, practical(through), color) } as const;
}
