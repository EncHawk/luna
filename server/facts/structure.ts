import type { Fact, Phase } from "../../shared/types";
import { distance, file, rank, squareAt } from "../chess/attacks";
import type { Position } from "../chess/position";
import { fact, sideName } from "./common";

export function phase(position: Position): Phase {
  const material = position.material();
  if (material.white + material.black <= 26 || !material.counts.w.q && !material.counts.b.q && material.white + material.black <= 36) return "endgame";
  return Number(position.fen().split(" ")[5]) <= 12 ? "opening" : "middlegame";
}
export function structureFacts(position: Position): Fact[] {
  const result: Fact[] = [], board = position.pieces(), noQueens = !board.some(p => p.type === "q");
  for (const side of ["w", "b"] as const) {
    const pawns = board.filter(p => p.type === "p" && p.color === side), enemy = board.filter(p => p.type === "p" && p.color !== side);
    const forward = side === "w" ? 1 : -1;
    const addPawn = (type: "isolated" | "doubled" | "passed" | "protected_passed" | "islands", squares: typeof pawns[number]["square"][], count?: number) => result.push(fact({
      type: "pawn_structure", side, squares, pieces: squares.map(sq => `P${sq}`), salience: type.includes("passed") ? 45 : 20,
      data: { type, squares, ...(count === undefined ? {} : { count }) }, text: `${sideName(side)} ${type.replaceAll("_", " ")}: ${type === "islands" ? count : squares.join(", ")}.`,
    }));
    const files = [...new Set(pawns.map(p => file(p.square)))].sort((a, b) => a - b);
    if (files.length) addPawn("islands", pawns.map(p => p.square), files.filter((x, i) => i === 0 || x !== files[i - 1]! + 1).length);
    for (const x of files) {
      const group = pawns.filter(p => file(p.square) === x);
      if (group.length > 1) addPawn("doubled", group.map(p => p.square));
    }
    for (const pawn of pawns) {
      if (!pawns.some(p => Math.abs(file(p.square) - file(pawn.square)) === 1)) addPawn("isolated", [pawn.square]);
      const passed = !enemy.some(p => Math.abs(file(p.square) - file(pawn.square)) <= 1 && (rank(p.square) - rank(pawn.square)) * forward > 0);
      if (!passed) continue;
      addPawn("passed", [pawn.square]);
      if (position.defenders(pawn.square).some(sq => pawns.some(p => p.square === sq))) addPawn("protected_passed", [pawn.square]);
      if (noQueens && phase(position) === "endgame") {
        const promotion = squareAt(file(pawn.square), side === "w" ? 7 : 0)!;
        const kingDistances = { w: distance(board.find(p => p.type === "k" && p.color === "w")!.square, promotion), b: distance(board.find(p => p.type === "k" && p.color === "b")!.square, promotion) };
        result.push(fact({ type: "passed_race", side, squares: [pawn.square, promotion], pieces: [`P${pawn.square}`], salience: 50,
          data: { pawn: pawn.square, distance: Math.abs(rank(promotion) - rank(pawn.square)), kingDistances }, text: `${sideName(side)} pawn on ${pawn.square} is ${Math.abs(rank(promotion) - rank(pawn.square))} ranks from promotion.` }));
      }
    }
    for (const p of board.filter(p => p.color === side)) {
      const kinds: ("open_file" | "semi_open_file" | "seventh_rank" | "outpost")[] = [];
      if (p.type === "r") {
        if (!pawns.some(pawn => file(pawn.square) === file(p.square))) kinds.push(enemy.some(pawn => file(pawn.square) === file(p.square)) ? "semi_open_file" : "open_file");
        if (rank(p.square) === (side === "w" ? 6 : 1)) kinds.push("seventh_rank");
      }
      const relativeRank = side === "w" ? rank(p.square) + 1 : 8 - rank(p.square);
      if (p.type === "n" && relativeRank >= 4 && relativeRank <= 6 && position.defenders(p.square).some(sq => pawns.some(pawn => pawn.square === sq)) &&
        !enemy.some(pawn => Math.abs(file(pawn.square) - file(p.square)) === 1 && (rank(pawn.square) - rank(p.square)) * forward > 0)) kinds.push("outpost");
      for (const kind of kinds) result.push(fact({ type: "activity", side, squares: [p.square], pieces: [`${p.type.toUpperCase()}${p.square}`], salience: 25,
        data: { piece: p.type, square: p.square, kind }, text: `${sideName(side)} ${p.type.toUpperCase()} on ${p.square}: ${kind.replaceAll("_", " ")}.` }));
    }
    if (Number(position.fen().split(" ")[5]) <= 12) {
      const undeveloped = board.filter(p => p.color === side && (p.type === "n" && ["b", "g"].includes(p.square[0]!) || p.type === "b" && ["c", "f"].includes(p.square[0]!)) && rank(p.square) === (side === "w" ? 0 : 7)).map(p => p.square);
      const centre = pawns.filter(p => ["d", "e"].includes(p.square[0]!)).map(p => p.square);
      result.push(fact({ type: "development", side, squares: [...undeveloped, ...centre], pieces: undeveloped.map(sq => board.find(p => p.square === sq)!.type.toUpperCase() + sq), salience: 25,
        data: { undeveloped, centre }, text: `${sideName(side)} has ${undeveloped.length} minor pieces on starting squares.` }));
    }
  }
  return result;
}
