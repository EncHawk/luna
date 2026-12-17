import type { PrepInsight } from "../../shared/prep";
import type { Color, Square } from "../../shared/types";
import type { Position } from "../chess/position";
/** Shared pure formation predicates extracted from Prep Studio, without plan inference. */
export function formationInsights(position: Position): PrepInsight[] {
    const result: PrepInsight[] = [], pieces = position.pieces();
    const add = (id: string, text: string, squares: Square[]) => result.push({ id, kind: "structure", fen: position.fen(), text, squares, source: "board" });
    const pawns = (color: Color) => pieces.filter(p => p.color === color && p.type === "p").map(p => p.square);
    const mirror = (square: Square): Square => `${square[0]}${9 - Number(square[1])}` as Square;
    for (const color of ["w", "b"] as const) {
        const own = pawns(color), enemy = pawns(color === "w" ? "b" : "w"), label = color === "w" ? "White" : "Black";
        const sq = (square: Square) => color === "w" ? square : mirror(square);
        const has = (...squares: Square[]) => squares.every(square => own.includes(sq(square)));
        const opposing = (...squares: Square[]) => squares.every(square => enemy.includes(sq(square)));
        const file = (letter: string) => own.some(square => square[0] === letter), enemyFile = (letter: string) => enemy.some(square => square[0] === letter);
        const queenPawn = own.find(square => square[0] === "d");
        if (queenPawn && !file("c") && !file("e"))
            add(`iqp-${color}`, `${label} has an isolated queen pawn on ${queenPawn}; no friendly pawns remain on adjacent files.`, [queenPawn]);
        if (has("c4", "d4") && !file("b") && !file("e"))
            add(`hanging-${color}`, `${label} has a hanging-pawn formation on ${sq("c4")} and ${sq("d4")}; no friendly pawns remain on the neighbouring b/e files.`, [sq("c4"), sq("d4")]);
        if (has("d4") && !file("c") && opposing("c6", "d5") && !enemyFile("e"))
            add(`carlsbad-${color}`, `${label} has a Carlsbad-type c/d pawn asymmetry. This is a board pattern, not an opening-history identification.`, [sq("d4"), sq("c6"), sq("d5")]);
        if (has("c4", "e4") && opposing("d6") && !file("d"))
            add(`maroczy-${color}`, `${label} has a Maroczy-type bind formation with pawns on ${sq("c4")} and ${sq("e4")} opposite a pawn on ${sq("d6")}.`, [sq("c4"), sq("e4"), sq("d6")]);
        if (has("a3", "b3", "d3", "e3") && !file("c") && opposing("c5"))
            add(`hedgehog-${color}`, `${label} has a hedgehog pawn shell. Activity and breaks still need engine verification.`, [sq("a3"), sq("b3"), sq("d3"), sq("e3")]);
        if (has("d5", "e4") && opposing("d6", "e5"))
            add(`kid-chain-${color}`, `${label} has the closed King's Indian-type d/e pawn-chain pattern.`, [sq("d5"), sq("e4"), sq("d6"), sq("e5")]);
        if (has("d4", "e5") && opposing("d5", "e6"))
            add(`french-chain-${color}`, `${label} has the French-type locked d/e pawn-chain pattern.`, [sq("d4"), sq("e5"), sq("d5"), sq("e6")]);
    }
    return result;
}
