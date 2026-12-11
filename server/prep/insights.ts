import type { PrepInsight } from "../../shared/prep";
import type { Color, Square } from "../../shared/types";
import type { Position } from "../chess/position";
import { computeFacts } from "../facts";
import { fullPieceNames } from "../facts/narration";
/** Exact, history-free board predicates. Pattern names describe formations, never guaranteed plans. */
export function middlegameInsights(position: Position): PrepInsight[] {
  const result: PrepInsight[] = [], pieces = position.pieces();
  const add = (id: string, text: string, squares: Square[], kind: "structure" | "plan" = "structure") => result.push({ id, kind, fen: position.fen(), text, squares, source: "board" });
  const pawns = (color: Color) => pieces.filter(piece => piece.color === color && piece.type === "p").map(piece => piece.square);
  const mirror = (square: Square): Square => `${square[0]}${9 - Number(square[1])}` as Square;
  for (const color of ["w", "b"] as const) {
    const own = pawns(color), enemy = pawns(color === "w" ? "b" : "w"), label = color === "w" ? "White" : "Black";
    const sq = (square: Square) => color === "w" ? square : mirror(square);
    const has = (...squares: Square[]) => squares.every(square => own.includes(sq(square)));
    const opposing = (...squares: Square[]) => squares.every(square => enemy.includes(sq(square)));
    const file = (letter: string) => own.some(square => square[0] === letter), enemyFile = (letter: string) => enemy.some(square => square[0] === letter);
    const queenPawn = own.find(square => square[0] === "d");
    if (queenPawn && !file("c") && !file("e")) add(`iqp-${color}`, `${label} has an isolated queen pawn on ${queenPawn}; no friendly pawns remain on adjacent files.`, [queenPawn]);
    if (has("c4", "d4") && !file("b") && !file("e")) add(`hanging-${color}`, `${label} has a hanging-pawn formation on ${sq("c4")} and ${sq("d4")}; no friendly pawns remain on the neighbouring b/e files.`, [sq("c4"), sq("d4")]);
    if (has("d4") && !file("c") && opposing("c6", "d5") && !enemyFile("e")) add(`carlsbad-${color}`, `${label} has a Carlsbad-type c/d pawn asymmetry. This is a board pattern, not an opening-history identification.`, [sq("d4"), sq("c6"), sq("d5")]);
    if (has("c4", "e4") && opposing("d6") && !file("d")) add(`maroczy-${color}`, `${label} has a Maroczy-type bind formation with pawns on ${sq("c4")} and ${sq("e4")} opposite a pawn on ${sq("d6")}.`, [sq("c4"), sq("e4"), sq("d6")]);
    if (has("a3", "b3", "d3", "e3") && !file("c") && opposing("c5")) add(`hedgehog-${color}`, `${label} has a hedgehog pawn shell. Activity and breaks still need engine verification.`, [sq("a3"), sq("b3"), sq("d3"), sq("e3")]);
    if (has("d5", "e4") && opposing("d6", "e5")) add(`kid-chain-${color}`, `${label} has the closed King's Indian-type d/e pawn-chain pattern.`, [sq("d5"), sq("e4"), sq("d6"), sq("e5")]);
    if (has("d4", "e5") && opposing("d5", "e6")) add(`french-chain-${color}`, `${label} has the French-type locked d/e pawn-chain pattern.`, [sq("d4"), sq("e5"), sq("d5"), sq("e6")]);
    const files = "abcdefgh";
    for (const letter of files) if (!file(letter)) add(`file-${color}-${letter}`, `${label}: the ${letter}-file is ${enemyFile(letter) ? "half-open (only opposing pawns remain)" : "open (no pawns of either colour)"}.`, [], "plan");
    let weak = 0;
    for (const letter of "cdef") for (const relativeRank of [4, 5, 6]) {
      const square = sq(`${letter}${relativeRank}` as Square);
      if (weak >= 2 || pieces.some(piece => piece.square === square) || !position.attackers(square, color).some(from => own.includes(from))) continue;
      const ahead = enemy.some(pawn => Math.abs(pawn.charCodeAt(0) - square.charCodeAt(0)) === 1 && (Number(pawn[1]) - Number(square[1])) * (color === "w" ? 1 : -1) > 0);
      if (!ahead) { add(`weak-square-${color}-${square}`, `${label} has a pawn-supported outpost candidate on ${square}; current enemy pawns ahead on adjacent files cannot challenge it without changing files.`, [square], "plan"); weak++; }
    }
  }
  const central = pieces.filter(piece => piece.type === "p" && "de".includes(piece.square[0]!));
  if (!central.length) add("open-centre", "Open centre: no pawns remain on the d/e files.", []);
  const locks = pawns("w").filter(square => "de".includes(square[0]!) && pawns("b").includes(`${square[0]}${Number(square[1]) + 1}` as Square));
  if (locks.length) add("closed-centre", "Closed centre: opposing pawns lock at least one central file.", locks);
  for (const [index, fact] of computeFacts(position).filter(f => ["pawn_structure", "activity", "king_safety", "development"].includes(f.type)).entries()) add(`fact-${fact.type}-${fact.side}-${index}`, fullPieceNames(fact.text), fact.squares, "plan");
  for (const move of position.legalMoves()) {
    const piece = pieces.find(piece => piece.square === move.from); if (piece?.type !== "p" || move.captured) continue;
    const after = position.play(move.uci);
    const contact = after.pieces().some(target => target.type === "p" && target.color !== position.turn && after.attackers(target.square, position.turn).includes(move.to));
    if (contact) add(`pawn-contact-${move.uci}`, "Legal pawn-contact candidate: the origin and destination are highlighted. Whether the break works requires the engine lines.", [move.from, move.to], "plan");
  }
  return result;
}
