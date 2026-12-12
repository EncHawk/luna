import { formationInsights } from "./formations";
import type { Color, Level, Move, PieceType, Square } from "../../shared/types";
import type { Position } from "../chess/position";
import { attacks, file, opposite, rank, squareAt } from "../chess/attacks";
import { forTurn } from "./common";
import { hangingFacts } from "./hanging";
import { kingSafetyFacts } from "./king-safety";
import { structureFacts } from "./structure";
import { lineFacts, moveTactics } from "./tactics";
export const conceptKinds = ["open_file", "semi_open_file", "seventh_rank", "doubled_rooks", "qr_battery", "connected_rooks", "fianchetto", "long_diagonal_open", "long_diagonal_blocked", "qb_battery", "bishop_pair", "outpost", "centralisation", "central_control", "hole", "development", "castle_kingside", "castle_queenside", "pawn_shield", "king_file", "king_centre", "luft", "passed_pawn", "isolated_pawn", "doubled_pawns", "backward_pawn", "pawn_chain", "pawn_majority", "pawn_break", "open_centre", "closed_centre", "pin", "skewer", "fork", "discovered_attack", "hanging_piece", "overloaded_defender", "back_rank_mate", "mating_threat"] as const;
export type ConceptKind = typeof conceptKinds[number];
export interface BoardConcept {
    detector?: string;
    key: string;
    kind: ConceptKind | string;
    side: Color;
    weight: number;
    squares: Square[];
    data: Record<string, unknown>;
}
export interface ConceptDelta extends BoardConcept {
    change: "gains" | "loses" | "keeps";
    newness: number;
}
// Extension point for Prep Studio's IQP/hanging-pawns/Carlsbad/Maroczy snapshot detector.
export type DetectorFailure=(detector:string,error:unknown)=>void;
export type ConceptDetector = (position: Position) => BoardConcept[];
const names: Record<PieceType, string> = { p: "pawn", n: "knight", b: "bishop", r: "rook", q: "queen", k: "king" };
const home = (color: Color) => color === "w" ? 0 : 7;
const forward = (color: Color) => color === "w" ? 1 : -1;
const center: Square[] = ["d4", "e4", "d5", "e5"];
export function conceptsAt(p: Position, extra: readonly ConceptDetector[] = [], onFailure?:DetectorFailure): BoardConcept[] {
    const board = p.pieces(), result: BoardConcept[] = [];
    const failed=new Set<string>();
    const run=(name:string,fn:()=>void)=>{if(failed.has(name))return;const start=result.length;try{fn();for(const c of result.slice(start))c.detector=name;}catch(error){failed.add(name);for(let i=result.length-1;i>=0;i--)if(i>=start||result[i]!.detector===name)result.splice(i,1);onFailure?.(name,error);}};
    const add = (kind: ConceptKind, side: Color, key: string, squares: Square[], data: Record<string, unknown>, weight: number) => result.push({ kind, side, key: `${kind}:${side}:${key}`, squares, data, weight });
    for (const side of ["w", "b"] as const) {
        const own = board.filter(x => x.color === side), pawns = own.filter(x => x.type === "p"), enemyPawns = board.filter(x => x.color !== side && x.type === "p"), king = own.find(x => x.type === "k")!;
        const sliders = own.filter(x => x.type === "r" || x.type === "q"), rooks = own.filter(x => x.type === "r"), bishops = own.filter(x => x.type === "b");
        run("files_ranks",()=>{
        for (const piece of sliders) {
            const fp = pawns.some(x => file(x.square) === file(piece.square)), ep = enemyPawns.some(x => file(x.square) === file(piece.square));
            if (!fp)
                add(ep ? "semi_open_file" : "open_file", side, `${piece.type}:${piece.square[0]}`, [piece.square], { piece: piece.type, file: piece.square[0] }, piece.type === "q" ? (ep ? 30 : 40) : (ep ? 60 : 75));
            if (piece.type === "r" && rank(piece.square) === (side === "w" ? 6 : 1))
                add("seventh_rank", side, piece.square[0]!, [piece.square], { rank: side === "w" ? 7 : 2 }, 80);
        }
        for (let i = 0; i < sliders.length; i++)
            for (const b of sliders.slice(i + 1)) {
                const a = sliders[i]!, sameFile = file(a.square) === file(b.square), connected = attacks(board, a.square, b.square);
                if (a.type === "r" && b.type === "r" && connected)
                    add("connected_rooks", side, "pair", [a.square, b.square], {}, 55);
                if (sameFile && connected && (a.type === "r" || b.type === "r"))
                    add(a.type === "r" && b.type === "r" ? "doubled_rooks" : "qr_battery", side, a.square[0]!, [a.square, b.square], { file: a.square[0] }, 75);
            }
        });
        run("diagonals",()=>{
        if (bishops.length >= 2)
            add("bishop_pair", side, "pair", bishops.map(x => x.square), {}, 60);
        for (const b of bishops) {
            const sq = b.square, front = squareAt(file(sq), rank(sq) + forward(side));
            if (["b2", "g2", "b7", "g7"].includes(sq) && rank(sq) === (side === "w" ? 1 : 6) && pawns.some(x => x.square === front))
                add("fianchetto", side, sq, [sq, front!], { diagonal: file(sq) === rank(sq) ? "a1-h8" : "h1-a8", wing: sq[0] === "b" ? "kingside" : "queenside" }, 95);
            const diagonal = file(sq) === rank(sq) ? "a1-h8" : file(sq) + rank(sq) === 7 ? "h1-a8" : null;
            if (diagonal) {
                const blockers = board.filter(x => x.square !== sq && (diagonal === "a1-h8" ? file(x.square) === rank(x.square) : file(x.square) + rank(x.square) === 7));
                add(blockers.length ? "long_diagonal_blocked" : "long_diagonal_open", side, diagonal, [sq, ...blockers.map(x => x.square)], { diagonal, blockers: blockers.map(x => x.square) }, blockers.length ? 45 : 70);
            }
            for (const q of own.filter(x => x.type === "q"))
                if (Math.abs(file(q.square) - file(sq)) === Math.abs(rank(q.square) - rank(sq)) && attacks(board, sq, q.square))
                    add("qb_battery", side, `${Math.sign(file(q.square) - file(sq))}:${file(sq) - rank(sq)}:${file(sq) + rank(sq)}`, [sq, q.square], {}, 70);
        }
        });
        run("squares_development",()=>{
        for (const piece of own.filter(x => x.type === "n" || x.type === "b")) {
            const relative = side === "w" ? rank(piece.square) + 1 : 8 - rank(piece.square);
            const pawnCanAttack = enemyPawns.some(x => Math.abs(file(x.square) - file(piece.square)) === 1 && (rank(x.square) - rank(piece.square)) * forward(side) > 0);
            if (relative >= 4 && relative <= 6 && !pawnCanAttack && pawns.some(x => attacks(board, x.square, piece.square)))
                add("outpost", side, piece.square, [piece.square], { piece: piece.type, pawnSupported: true }, 85);
            if (file(piece.square) >= 2 && file(piece.square) <= 5 && rank(piece.square) >= 2 && rank(piece.square) <= 5)
                add("centralisation", side, `${piece.type}:${piece.square}`, [piece.square], { piece: piece.type }, 55);
        }
        const developed = own.filter(x => (x.type === "n" || x.type === "b") && rank(x.square) !== home(side));
        add("development", side, String(developed.length), developed.map(x => x.square), { count: developed.length }, 65);
        for (const sq of center)
            if (p.attackers(sq, side).length)
                add("central_control", side, sq, [sq], { square: sq, attackers: p.attackers(sq, side) }, 50);
        for (const sq of center.filter(sq => rank(sq) === (side === "w" ? 3 : 4))) {
            const canDefend = pawns.some(x => Math.abs(file(x.square) - file(sq)) === 1 && (rank(sq) - rank(x.square)) * forward(side) > 0);
            if (!canDefend && !pawns.some(x => x.square === sq))
                add("hole", side, sq, [sq], { square: sq }, 55);
        }
        });
        run("king_safety",()=>{
        const safety = kingSafetyFacts(p).find(f => f.side === side)!;
        if (safety.type === "king_safety") {
            add("pawn_shield", side, `${king.square}:${safety.data.shield.length}`, [king.square, ...safety.data.shield], { count: safety.data.shield.length, king: king.square }, 70);
            if (!board.some(x => x.type === "p" && file(x.square) === file(king.square)))
                add("king_file", side, king.square[0]!, [king.square], { file: king.square[0] }, 75);
        }
        const rights = p.fen().split(" ")[2]!;
        if ([3, 4].includes(file(king.square)) && rank(king.square) === home(side) && !(side === "w" ? /[KQ]/ : /[kq]/).test(rights) && p.material().white + p.material().black > 24)
            add("king_centre", side, king.square, [king.square], {}, 65);
        const turn = forTurn(p, side);
        if (rank(king.square) === home(side) && [1, 2, 6, 7].includes(file(king.square)) && turn)
            for (const m of turn.legalMoves().filter(m => m.from === king.square && !m.captured && rank(m.to) === home(side) + forward(side)))
                add("luft", side, m.to, [king.square, m.to], { square: m.to }, 65);
        });
        run("pawn_structure",()=>{
        for (const f of structureFacts(p).filter(f => f.side === side))
            if (f.type === "pawn_structure" && ["passed", "isolated", "doubled"].includes(f.data.type))
                add(f.data.type === "passed" ? "passed_pawn" : f.data.type === "isolated" ? "isolated_pawn" : "doubled_pawns", side, (f.data.type === "doubled" ? f.squares[0]![0] : f.squares.join("/"))!, f.squares, { squares: f.squares }, f.data.type === "passed" ? 85 : 55);
        for (const pawn of pawns) {
            const front = squareAt(file(pawn.square), rank(pawn.square) + forward(side));
            if (front && pawns.some(x => Math.abs(file(x.square) - file(pawn.square)) === 1 && (rank(x.square) - rank(pawn.square)) * forward(side) > 0) && !pawns.some(x => Math.abs(file(x.square) - file(pawn.square)) === 1 && (rank(x.square) - rank(pawn.square)) * forward(side) <= 0) && enemyPawns.some(x => attacks(board, x.square, front)))
                add("backward_pawn", side, pawn.square, [pawn.square, front], {}, 60);
            for (const other of pawns)
                if (attacks(board, pawn.square, other.square))
                    add("pawn_chain", side, `${pawn.square}/${other.square}`, [pawn.square, other.square], {}, 60);
            for (const enemy of enemyPawns)
                if (attacks(board, pawn.square, enemy.square))
                    add("pawn_break", side, `${pawn.square}/${enemy.square}`, [pawn.square, enemy.square], {}, 80);
        }
        for (const [zone, files] of [["queenside", "abc"], ["centre", "de"], ["kingside", "fgh"]] as const) {
            const ours = pawns.filter(x => files.includes(x.square[0]!)).length, theirs = enemyPawns.filter(x => files.includes(x.square[0]!)).length;
            if (ours > theirs)
                add("pawn_majority", side, zone, [], { zone, ours, theirs }, 50);
        }
        });
        run("defender_workload",()=>{
        for (const defender of own) {
            const targets = own.filter(x => x.type !== "k" && p.attackers(x.square, opposite(side)).length && p.defenders(x.square).length === 1 && p.defenders(x.square)[0] === defender.square);
            if (targets.length >= 2)
                add("overloaded_defender", side, defender.square, [defender.square, ...targets.map(x => x.square)], { targets: targets.map(x => x.square), piece: defender.type }, 70);
        }        });

    }
    run("centre",()=>{
    const centralPawns = board.filter(x => x.type === "p" && ["d", "e"].includes(x.square[0]!));
    if (["d", "e"].some(f => !centralPawns.some(x => x.square[0] === f)))
        add("open_centre", "w", "centre", centralPawns.map(x => x.square), {}, 65);
    if (centralPawns.some(a => a.color === "w" && centralPawns.some(b => b.color === "b" && file(a.square) === file(b.square) && rank(b.square) - rank(a.square) === 1)))
        add("closed_centre", "w", "centre", centralPawns.map(x => x.square), {}, 65);
    });
    run("line_tactics",()=>{
    for (const f of lineFacts(p))
        add(f.type as "pin" | "skewer", f.side, f.squares.slice(1).join("/"), f.squares, { ...f.data }, f.salience + 25);
    });
    run("hanging",()=>{
    for(const f of hangingFacts(p)) add("hanging_piece",f.side,f.squares.join("/"),f.squares,{...f.data},f.salience+25);
    });
    run("formations",()=>{
    for (const f of formationInsights(p)) {
        const match = /^(iqp|hanging|carlsbad|maroczy|hedgehog|kid-chain|french-chain)-(w|b)$/.exec(f.id);
        if (match)
            result.push({ key: `formation:${f.id}`, kind: match[1] === "hanging" ? "hanging_pawns" : match[1]!.replaceAll("-", "_"), side: match[2] as Color, weight: 75, squares: f.squares, data: { formation: f.id } });
    }
    });
    for (const [i,detector] of extra.entries())run(`extension_${i}`,()=>{const found=detector(p);if(!Array.isArray(found)||found.some(c=>typeof c.key!=="string"||typeof c.kind!=="string"||!Number.isFinite(c.weight)))throw new Error("Invalid concept result");result.push(...found);});
    return result.sort((a, b) => a.key.localeCompare(b.key));
}
export function conceptDeltas(before: Position, move: Move, extra: readonly ConceptDetector[] = [], snapshot: (p: Position) => BoardConcept[] = p => conceptsAt(p, extra), onFailure?:DetectorFailure): ConceptDelta[] {
    const after = before.play(move.uci), old = snapshot(before), next = snapshot(after), oldKeys = new Set(old.map(c => c.key)), nextKeys = new Set(next.map(c => c.key));
    const changes: ConceptDelta[] = [...next.filter(c => !oldKeys.has(c.key)).map(c => ({ ...c, change: "gains" as const, newness: 1 })), ...old.filter(c => !nextKeys.has(c.key)).map(c => ({ ...c, change: "loses" as const, newness: .8 }))];
    // Count/position maintenance isn't the creation of a fresh concept.
    const filtered = changes.filter(c => !(c.kind === "pawn_shield" && !/[bcgh]/.test(String(c.data.king ?? "")[0] ?? "")) && !(c.kind === "centralisation" && c.change === "gains" && (c.squares[0] !== move.to || (file(move.from) >= 2 && file(move.from) <= 5 && rank(move.from) >= 2 && rank(move.from) <= 5))) && !(["development", "pawn_shield"].includes(c.kind) && c.change === "loses") && !(c.kind === "development" && Number(c.data.count) <= Number(old.find(x => x.kind === "development" && x.side === c.side)?.data.count ?? 0)) && !(c.kind === "pawn_shield" && (c.data.king !== old.find(x => x.kind === "pawn_shield" && x.side === c.side)?.data.king || Number(c.data.count) >= Number(old.find(x => x.kind === "pawn_shield" && x.side === c.side)?.data.count ?? 0))));
    for(let i=filtered.length-1;i>=0;i--){const c=filtered[i]!;
        if(["king_file","luft"].includes(c.kind)&&before.pieces().find(p=>p.type==="k"&&p.color===c.side)?.square!==after.pieces().find(p=>p.type==="k"&&p.color===c.side)?.square){filtered.splice(i,1);continue;}
        if(c.kind==="hanging_piece"&&c.change==="loses"){
            const square=c.side===before.turn&&c.squares[0]===move.from?move.to:c.squares[0];
            const survivor=after.pieces().find(p=>p.square===square&&p.color===c.side);
            if(!survivor){filtered.splice(i,1);continue;}c.data={...c.data,piece:survivor.type,rescued:true,square};
        }
    }

    for (let i = filtered.length - 1; i >= 0; i--) {
        const c = filtered[i]!;
        if (["passed_pawn", "isolated_pawn", "backward_pawn", "hanging_piece"].includes(c.kind) && ((c.change === "gains" && c.squares[0] === move.to && old.some(x => x.kind === c.kind && x.side === c.side && x.squares[0] === move.from)) || (c.change === "loses" && c.squares[0] === move.from && next.some(x => x.kind === c.kind && x.side === c.side && x.squares[0] === move.to))))
            filtered.splice(i, 1);
    }
    const mover = before.pieces().find(p => p.square === move.from)!;
    if (mover.type === "b" && old.some(c => c.kind === "bishop_pair" && c.side === before.turn) && next.some(c => c.kind === "bishop_pair" && c.side === before.turn))
        filtered.push({ ...next.find(c => c.kind === "bishop_pair" && c.side === before.turn)!, change: "keeps", newness: .4 });
    try{
    for (const f of moveTactics(before, move.uci))
        if (["fork", "discovered", "mate_threat"].includes(f.type)) {
            const kind = f.type === "discovered" ? "discovered_attack" : f.type === "mate_threat" ? "checkmate" : "fork";
            filtered.push({ key: `${kind}:${before.turn}:${move.uci}`, kind, side: before.turn, weight: f.salience + 25, squares: f.squares, data: { ...f.data }, change: "gains", newness: 1 });
            if (f.type === "mate_threat" && (before.pieces().find(x => x.square === move.from)?.type === "r" || before.pieces().find(x => x.square === move.from)?.type === "q") && after.pieces().some(x => x.type === "k" && x.color === after.turn && rank(x.square) === home(x.color)))
                filtered.push({ key: `back_rank_mate:${move.uci}`, kind: "back_rank_mate", side: before.turn, weight: 120, squares: f.squares, data: {}, change: "gains", newness: 1 });
        }
    }catch(error){onFailure?.("move_tactics",error);}
    try{
    const nextTurn=forTurn(after,before.turn);
    if(nextTurn&&!before.legalMoves().some(m=>m.flags.includes("mate"))){
        const mate=nextTurn.legalMoves().find(m=>m.flags.includes("mate"));
        if(mate&&moveTactics(nextTurn,mate.uci).some(f=>f.type==="mate_threat"))filtered.push({key:`mating_threat:${move.uci}`,kind:"mating_threat",side:before.turn,weight:105,squares:[move.from,move.to],data:{threatUci:mate.uci,threatFen:nextTurn.fen()},change:"gains",newness:1});
    }
    }catch(error){onFailure?.("mating_threat",error);}
    if (move.flags.includes("castle"))
        filtered.push({ key: `castle:${move.uci}`, kind: file(move.to) > 4 ? "castle_kingside" : "castle_queenside", side: before.turn, weight: 95, squares: [move.from, move.to], data: {}, change: "gains", newness: 1 });
    for (const c of filtered)
        if (["open_centre", "closed_centre"].includes(c.kind))
            c.side = before.turn;
    for (const c of filtered)
        c.data = { ...c.data, moved: c.squares[0] === move.to, mover: mover.type };
    return filtered.sort((a, b) => b.weight * b.newness - a.weight * a.newness || a.key.localeCompare(b.key));
}
/** Fixed level templates; the model never supplies terminology or English. */
export function conceptPhrase(c: ConceptDelta, level: Level, actor: Color): string {
    const yours = c.side === actor ? "your" : "the opponent's", lose = c.change === "loses", gloss = (word: string, definition: string) => level === "beginner" ? `${word} (${definition})` : word;
    const sq = c.squares[0], piece = names[c.data.piece as PieceType] ?? "piece", f = String(c.data.file ?? sq?.[0] ?? ""), diag = String(c.data.diagonal ?? "a1-h8");
    if(lose&&c.kind==="pin")return `breaks the pin on the piece on ${c.squares[1]}`;
    if(lose&&c.kind==="hanging_piece")return `gets ${yours} ${piece} out of a hanging-piece situation`;
    if (lose && c.kind === "central_control")
        return `gives up control of the central square ${sq}`;
    if (lose && c.kind === "centralisation")
        return `moves ${yours} ${piece} away from the centre`;
    if (lose) {
        const term: Record<string, string> = { bishop_pair: "bishop pair", connected_rooks: "rook connection", fianchetto: "fianchetto setup", outpost: "pawn-supported outpost", pawn_chain: "pawn-chain link", pin: "pin", skewer: "skewer", hanging_piece: "hanging-piece problem", open_file: `access to the open ${f}-file`, semi_open_file: `access to the semi-open ${f}-file`, luft: "the king's flight square" };
        return `removes ${yours} ${term[c.kind] ?? c.kind.replaceAll("_", " ")}`;
    }
    switch (c.kind) {
        case "open_file": return c.data.moved ? `brings ${yours} ${piece} to the ${gloss(`open ${f}-file`, "a file with no pawns")}` : `opens the ${f}-file for ${yours} ${piece}`;
        case "semi_open_file": return c.data.moved ? `puts ${yours} ${piece} on the ${gloss(`semi-open ${f}-file`, "a file without your pawns")}` : `makes the ${f}-file semi-open for ${yours} ${piece}`;
        case "seventh_rank": return `puts ${yours} rook on the ${c.data.rank === 2 ? "second" : "seventh"} rank`;
        case "doubled_rooks": return `doubles ${yours} rooks on the ${f}-file`;
        case "qr_battery": return `creates a ${gloss("queen-and-rook battery", "two heavy pieces lined up")} on the ${f}-file`;
        case "connected_rooks": return `connects ${yours} rooks so they defend one another`;
        case "fianchetto": return c.data.moved ? `${gloss("fianchettos", "develops onto a flank diagonal")} ${yours} bishop onto the long ${diag} diagonal, aiming toward the ${c.data.wing}` : `completes ${yours} fianchetto setup on the long ${diag} diagonal`;
        case "long_diagonal_open": return `opens the long ${diag} diagonal for ${yours} bishop`;
        case "long_diagonal_blocked": return `places ${yours} bishop on the long ${diag} diagonal, currently blocked at ${c.squares.slice(1).join(", ")}`;
        case "qb_battery": return `lines up ${yours} queen and bishop in a diagonal ${gloss("battery", "two pieces aiming along one line")}`;
        case "bishop_pair": return `${c.change === "keeps" ? "preserves" : "establishes"} ${yours} ${gloss("bishop pair", "bishops covering both square colours")}`;
        case "outpost": return `establishes ${yours} ${piece} on a pawn-supported ${gloss("outpost", "a square current enemy pawns cannot advance to attack")} on ${sq}`;
        case "centralisation": return `centralises ${yours} ${piece}`;
        case "central_control": return `adds control of the central square ${sq}`;
        case "hole": return `creates a ${gloss("hole", "a square your pawns cannot defend")} on ${sq} in ${yours} pawn cover`;
        case "development": return `develops ${yours} minor piece off the back rank`;
        case "castle_kingside": return `castles kingside, moving the king and rook together`;
        case "castle_queenside": return `castles queenside, moving the king and rook together`;
        case "pawn_shield": return `weakens ${yours} ${gloss("pawn shield", "the pawns immediately in front of the king")}`;
        case "king_file": return c.data.mover === "k" && c.data.moved ? `moves ${yours} king onto the open ${f}-file` : `opens the ${f}-file toward ${yours} king`;
        case "king_centre": return `leaves ${yours} king in the centre without castling rights`;
        case "luft": return `gives ${yours} king ${gloss("luft", "a safe flight square")} on ${c.data.square}`;
        case "passed_pawn": return `creates ${yours} ${gloss("passed pawn", "no enemy pawn ahead on its own or adjacent files")} on ${sq}`;
        case "isolated_pawn": return `leaves ${yours} ${gloss("isolated pawn", "no friendly pawns on adjacent files")} on ${sq}`;
        case "doubled_pawns": return `leaves ${yours} ${gloss("doubled pawns", "two pawns on one file")} on ${c.squares.join(" and ")}`;
        case "backward_pawn": return `leaves ${yours} ${gloss("backward pawn", "behind adjacent pawns, with its advance controlled by an enemy pawn")} on ${sq}`;
        case "pawn_chain": return `links ${yours} pawns in a ${gloss("pawn chain", "one pawn protecting another")}`;
        case "pawn_majority": return `creates ${yours} ${c.data.zone} ${gloss("pawn majority", "more pawns than the opponent in that wing")}`;
        case "pawn_break": return `creates a ${gloss("pawn break", "pawn contact offering an exchange to change the structure")}`;
        case "open_centre": return `opens a central file`;
        case "closed_centre": return `locks central pawns into a ${gloss("closed centre", "opposing pawns blocking each other")}`;
        case "pin": return `creates a ${gloss("pin", "a piece shielding a more valuable target")} along ${c.squares.join("–")}`;
        case "skewer": return `creates a ${gloss("skewer", "two targets attacked along one line")} along ${c.squares.join("–")}`;
        case "fork": return `creates a ${gloss("fork", "one piece attacking two targets")}`;
        case "discovered_attack": return `opens a ${gloss("discovered attack", "moving one piece uncovers another's attack")}`;
        case "hanging_piece": return `leaves ${yours} ${gloss("hanging piece", "an undefended or exchange-losing target")} on ${sq}`;
        case "overloaded_defender": return `makes ${yours} ${piece} on ${sq} the sole defender of ${String((c.data.targets as unknown[]).length)} attacked pieces — a potential ${gloss("overloaded defender", "one piece covering multiple targets")}`;
        case "back_rank_mate": return `delivers ${gloss("back-rank mate", "the king is mated on its home rank")}`;
        case "mating_threat": return `creates a mate-in-one threat if the opponent does not respond`;
        case "checkmate": return `delivers checkmate`;
        case "iqp": return `creates ${yours} isolated queen pawn`;
        case "hanging_pawns": return `creates ${yours} hanging-pawn formation`;
        case "carlsbad": return `creates a Carlsbad-type pawn asymmetry`;
        case "maroczy": return `establishes a Maroczy-type bind`;
        case "hedgehog": return `forms a hedgehog pawn shell`;
        case "kid_chain": return `locks the centre into a King's Indian-type pawn chain`;
        case "french_chain": return `locks the centre into a French-type pawn chain`;
        default: return `${lose ? "removes" : "creates"} ${c.kind.replaceAll("_", " ")}`;
    }
}
