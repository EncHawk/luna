import seeds from "./concept-fixtures.json";
import type { SourcePosition } from "./sources";
import type { Square } from "../shared/types";
import { Position } from "../server/chess/position";
import { conceptDeltas } from "../server/facts/concepts";
import { fenKey, hash } from "./core";
const rareFirst = ["back_rank_mate", "mating_threat", "overloaded_defender", "skewer", "qr_battery", "doubled_rooks", "qb_battery", "bishop_pair", "king_centre", "backward_pawn", "luft", "long_diagonal_open", "seventh_rank", "outpost", "pawn_majority", "fianchetto", "pawn_shield", "king_file", "discovered_attack", "fork"];
/** Authored curricula, not game histories. Vary king placement within a seed family;
 * never move another piece, add material, change clocks for duplication, or invent scores.
 * Every accepted variant must retain the tested concept and a strict legal position. */
export function authoredFixtures(seed: string, quota: number, perFamily = 10): SourcePosition[] {
    const families = [...new Set(seeds.map(s => s.family))].sort((a, b) => { const ai = rareFirst.indexOf(a), bi = rareFirst.indexOf(b); return (ai < 0 ? 999 : ai) - (bi < 0 ? 999 : bi) || a.localeCompare(b); });
    const result: SourcePosition[] = [], seen = new Set<string>();
    for (const family of families) {
        let count = 0;
        for (const source of seeds.filter(s => s.family === family)) {
            const base = Position.fromStrictFen(source.fen), board = base.pieces(), rights = source.fen.split(" ")[2]!;
            const white = board.find(p => p.type === "k" && p.color === "w")!, black = board.find(p => p.type === "k" && p.color === "b")!;
            const choices = (color: "w" | "b", original: Square) => {
                if ((color === "w" ? /[KQ]/ : /[kq]/).test(rights))
                    return [original];
                const ranks = color === "w" ? [0, 1] : [7, 6], squares = ranks.flatMap(r => [..."abcdefgh"].map(f => `${f}${r + 1}` as Square));
                return [original, ...squares.filter(s => s !== original).sort((a, b) => hash(seed + family + a).localeCompare(hash(seed + family + b)))];
            };
            for (const wk of choices("w", white.square))
                for (const bk of choices("b", black.square)) {
                    if (count >= perFamily || result.length >= quota)
                        break;
                    if (wk === bk || board.some(p => p.type !== "k" && (p.square === wk || p.square === bk)))
                        continue;
                    const cells = Array.from({ length: 8 }, () => Array(8).fill(""));
                    for (const p of board) {
                        const sq = p.type === "k" ? (p.color === "w" ? wk : bk) : p.square;
                        cells[8 - Number(sq[1])]![sq.charCodeAt(0) - 97] = p.color === "w" ? p.type.toUpperCase() : p.type;
                    }
                    const placement = cells.map(row => { let s = "", empty = 0; for (const c of row) {
                        if (!c)
                            empty++;
                        else {
                            if (empty)
                                s += empty;
                            empty = 0;
                            s += c;
                        }
                    } return s + (empty || ""); }).join("/");
                    try {
                        const p = Position.fromStrictFen([placement, ...source.fen.split(" ").slice(1)].join(" ")), key = fenKey(p.fen());
                        if (seen.has(key))
                            continue;
                        const move = p.legalMoves().find(m => m.uci === source.move);
                        if (!move || !conceptDeltas(p, move).some(c => c.kind === source.concept && c.change === source.change))
                            continue;
                        seen.add(key);
                        result.push({ source: `authored_fixture:${family}`, family: `authored:${["back_rank_mate", "mating_threat"].includes(family) ? "back-rank" : ["fianchetto", "long_diagonal_open", "long_diagonal_blocked"].includes(family) ? "bishop-diagonal" : family}`, sourceKind: "authored_fixture", fen: p.fen(), move: move.uci });
                        count++;
                    }
                    catch { /* Invalid placements never enter the corpus. */ }
                }
            if (count >= perFamily || result.length >= quota)
                break;
        }
        if (result.length >= quota)
            break;
    }
    return result;
}
