import { START_FEN } from "../../shared/constants";
import { addLine, setComment, type MoveTree } from "../../shared/move-tree";
import type { OpeningLine } from "../../shared/openings";
import type { Chapter } from "../../shared/prep";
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
export function curatedSeeds(lines: OpeningLine[], color: "w" | "b") {
  const studyId = `prep-seed-${color}`;
  return CURATED_OPENINGS.map(([label, pattern], index) => {
    const candidates = lines.filter(line => pattern.test(line.name));
    if (!candidates.length) throw new Error(`Committed opening data missing curated family: ${label}`);
    // Prefer a practical tabiya, then retain a small set of named alternatives in the same family.
    const ordered = candidates.sort((a, b) => Number(a.uci.length < 12 || a.uci.length > 24) - Number(b.uci.length < 12 || b.uci.length > 24) || Math.abs(a.uci.length - 14) - Math.abs(b.uci.length - 14) || a.name.localeCompare(b.name));
    return { id: `${studyId}-${index}`, chapter: chapterFromLines(studyId, label, ordered.slice(0, 8), color) };
  });
}
