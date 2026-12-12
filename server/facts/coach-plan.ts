import type { CoachingPart, CoachingPlan, CoachingSection } from "../../shared/coaching";
import type { Color, EvidencePacket, ExplainRequest, Move, MoveRef, PieceType } from "../../shared/types";
import { conceptsAt, conceptDeltas, conceptPhrase, type BoardConcept, type ConceptDelta, type ConceptDetector } from "./concepts";
import { Position } from "../chess/position";
import { opposite } from "../chess/attacks";
import { hangingFacts, trappedFacts } from "./hanging";
import { structureFacts } from "./structure";
import { kingSafetyFacts } from "./king-safety";
const names: Record<PieceType, string> = { p: "pawn", n: "knight", b: "bishop", r: "rook", q: "queen", k: "king" };
const side = (color: Color) => color === "w" ? "White" : "Black";
const t = (text: string): CoachingPart => ({ text });
export interface Step {
    before: Position;
    after: Position;
    move: Move;
    part: CoachingPart;
    ply: number;
}
/** Illegal evidence is discarded as a whole, never interpreted as prose. SAN is always recomputed. */
export function replay(root: Position, line: string[], limit: number, role: MoveRef["role"]): Step[] {
    try {
        let p = root;
        const steps = line.map((uci, i) => {
            const move = p.legalMoves().find(m => m.uci === uci);
            if (!move)
                throw new Error("Illegal evidence");
            const before = p;
            p = p.play(uci);
            return { before, after: p, move, ply: i + 1 };
        });
        return steps.slice(0, limit).map((s, i) => ({ ...s, part: { text: s.move.san, move: { san: s.move.san, fenBefore: s.before.fen(), line: line.slice(i), lineSan: steps.slice(i).map(x => x.move.san), role: role === "played" && i > 0 ? "refutation" : role } } }));
    }
    catch {
        return [];
    }
}
function effect(step: Step): string {
    const { move: m, before: p, after } = step;
    if (m.flags.includes("mate"))
        return "delivering checkmate";
    if (m.captured)
        return `taking the ${names[m.captured]}${m.flags.includes("check") ? " with check" : ""}`;
    if (m.flags.includes("check"))
        return "giving check";
    if (m.flags.includes("castle"))
        return "moving the king and rook together by castling";
    const targets = after.pieces().filter(x => x.color !== p.turn && after.attackers(x.square, p.turn).includes(m.to));
    if (targets.length)
        return `attacking the ${names[targets[0]!.type]} on ${targets[0]!.square}`;
    return `putting the ${names[p.pieces().find(x => x.square === m.from)!.type]} on ${m.to}`;
}
const materialText = (root: Position, end: Position) => {
    const balance = end.material().balance, change = balance - root.material().balance;
    const net = change ? `${side(change > 0 ? "w" : "b")} has gained ${Math.abs(change)} material point${Math.abs(change)===1?"":"s"} on balance; ` : "";
    return net + (balance ? `${side(balance > 0 ? "w" : "b")} is ${Math.abs(balance)} point${Math.abs(balance)===1?"":"s"} ahead in material` : "material is level");
};
/** Only facts from replay/board algorithms and supplied engine scores enter the plan.
 * No model English, packet fact text, guessed intent or per-ply evaluation is used. */
export function buildCoachingPlan(packet: EvidencePacket, request: ExplainRequest, extraConcepts: readonly ConceptDetector[] = []): CoachingPlan {
    const root = Position.fromStrictFen(packet.position.fen), horizon = { beginner: 3, intermediate: 8, advanced: 12 }[request.level];
    const plan: CoachingPlan = { fen: root.fen(), level: request.level, horizon, facts: [] };
    const snapshots = new Map<string, BoardConcept[]>(), deltas = new Map<string, ConceptDelta[]>(), failedDetectors = new Set<string>();
    const report=(detector:string,error:unknown)=>{failedDetectors.add(detector);for(const values of snapshots.values())for(let i=values.length-1;i>=0;i--)if(values[i]!.detector===detector)values.splice(i,1);const gap={reason:`detector_failure: ${String(error).slice(0,300)}`,detector};plan.gaps??=[];if(!plan.gaps.some(g=>g.reason===gap.reason&&g.detector===detector))plan.gaps.push(gap);};
    const safe=<T>(name:string,fn:()=>T[],fallback:T[]=[]):T[]=>{try{return fn();}catch(error){report(name,error);return fallback;}};
    const snapshot = (p: Position) => { const fen = p.fen(); if (!snapshots.has(fen))
        snapshots.set(fen, conceptsAt(p, extraConcepts, report).filter(c=>!c.detector||!failedDetectors.has(c.detector))); return snapshots.get(fen)!; };
    const scoreConcept = (c: ConceptDelta, s: Step) => Math.round(c.weight * (c.side === s.before.turn ? 1.25 : 1) * (c.data.moved ? 1.15 : 1) * c.newness / (1 + .035 * (s.ply - 1)));
    const concepts = (s: Step) => { const key = s.before.fen() + s.move.uci; if (!deltas.has(key))
        deltas.set(key, conceptDeltas(s.before, s.move, extraConcepts, snapshot,report)); return deltas.get(key)!.sort((a, b) => scoreConcept(b, s) - scoreConcept(a, s) || a.key.localeCompare(b.key)); };
    const primaryConcept = (s: Step) => concepts(s).find(c => c.change !== "loses" || c.kind === "pin" || c.kind === "hanging_piece");
    const add = (kind: string, section: CoachingSection, priority: number, data: Record<string, unknown>, variants: CoachingPart[][], required = false) => {
        const id = `${section}.${kind}.${plan.facts.filter(f => f.section === section && f.kind === kind).length + 1}`;
        plan.facts.push({ id, kind, section, priority, data, variants, required });
    };
    const plain = (kind: string, section: CoachingSection, priority: number, data: Record<string, unknown>, a: string, b: string, required = false) => add(kind, section, priority, data, [[t(a)], [t(b)]], required);
    const best = packet.lines.find(l => l.rank === 1) ?? packet.lines[0];
    const assessing = !!packet.playedMove && ["why_mistake", "why_good", "human_vs_engine"].includes(request.type);
    const played = assessing ? packet.playedMove : undefined;
    let main: Step[] = [], better: Step[] = [];
    if (played) {
        const refutation = played.facts.refutation?.pvUci ?? packet.lines.find(l => l.move.uci === played.move.uci)?.pvUci.slice(1) ?? [];
        main = replay(root, [played.move.uci, ...refutation], request.level === "beginner" ? horizon : horizon + 1, "played");
        if (best && best.move.uci !== played.move.uci)
            better = replay(root, best.pvUci, horizon, "better");
    }
    else if (best)
        main = replay(root, best.pvUci, horizon, "better");
    if (request.type === "compare" && request.moves) {
        const lines = request.moves.map(uci => packet.lines.find(l => l.move.uci === uci));
        main = lines[0] ? replay(root, lines[0].pvUci, horizon, "better") : [];
        better = lines[1] ? replay(root, lines[1].pvUci, horizon, "better") : [];
    }
    if (request.type === "threat") {
        const probe = packet.threats.threatBefore;
        if (probe.real && probe.fen && probe.threatMove) {
            const line = replay(Position.fromStrictFen(probe.fen), probe.pvUci?.length ? probe.pvUci : [probe.threatMove.uci], horizon, "threat");
            if (line[0])
                add("threat", "opening", 100, { fen: probe.fen, uci: line[0].move.uci }, [[t("The supplied threat probe identifies "), line[0].part, t(`, ${effect(line[0])}.`)], [t("Watch the probe's threat: "), line[0].part, t(`, ${effect(line[0])}.`)]], true);
        }
        else
            plain("probe", "opening", 100, { skipped: probe.skipped ?? null }, probe.skipped ? `The threat probe was skipped (${probe.skipped.replaceAll("_", " ")}).` : "The supplied probe found no real threat.", probe.skipped ? `No threat result is available: ${probe.skipped.replaceAll("_", " ")}.` : "No real threat appears in the supplied probe.", true);
    }
    if (request.type !== "threat")
        for (const [kind, probe] of [["threat_before", packet.threats.threatBefore], ["threat_after", played ? packet.threats.threatAfter : undefined]] as const) {
            if (!probe?.real || !probe.fen || !probe.threatMove)
                continue;
            const steps = replay(Position.fromStrictFen(probe.fen), probe.pvUci?.length ? probe.pvUci : [probe.threatMove.uci], horizon, "threat"), first = steps[0];
            if (!first)
                continue;
            add(kind, kind === "threat_before" ? "opening" : "main", 75, { fen: probe.fen, uci: first.move.uci }, [[t(kind === "threat_before" ? "The opponent's probed threat is " : "The probe after your move identifies the threat "), first.part, t(`, ${effect(first)}.`)]]);
        }
    const threat = packet.threats.threatBefore;
    if (played && threat.real && threat.fen && threat.threatMove) {
        const source = replay(Position.fromStrictFen(threat.fen), [threat.threatMove.uci], 1, "threat")[0];
        const after = root.play(played.move.uci), reply = after.legalMoves().find(m => m.uci === threat.threatMove!.uci);
        if (source) {
            const reason = !reply ? "is no longer legal after your move" : source.move.flags.includes("mate") && !reply.flags.includes("mate") ? "is no longer checkmate after your move" : source.move.captured && reply.captured && after.see(reply) <= 0 ? "no longer wins material in the immediate exchange after your move" : null;
            if (reason)
                add("threat_parried", "main", 85, { fenBefore: source.before.fen(), fenAfter: after.fen(), uci: source.move.uci, replyLegal: !!reply, see: reply?.captured ? after.see(reply) : null, ply: 1 }, [[t("The probe's threat "), source.part, t(` ${reason}.`)]]);
        }
    }
    const opening = (steps: Step[], section: "opening" | "better", isPlayed = false) => {
        const first = steps[0];
        if (!first)
            return;
        const intro = section === "better" ? (request.type === "compare" ? "Compare that with " : "Instead, try ") : isPlayed ? "You played " : "Let's start with ";
        const concept = primaryConcept(first);
        const variants = concept ? [[t(intro), first.part, t(`. That ${first.move.captured ? effect(first).replace(/^taking/, "takes") + " and " : ""}${conceptPhrase(concept, request.level, root.turn)}.`)]] : [[t(intro), first.part, t(`, ${effect(first)}.`)], [t(intro), first.part, t(`. That ${effect(first).replace(/^(delivering|taking|giving|moving|attacking|putting)/, word => ({ delivering: "delivers", taking: "takes", giving: "gives", moving: "moves", attacking: "attacks", putting: "puts" }[word]!))}.`)]];
        add("idea", section, 100, { fen: first.before.fen(), uci: first.move.uci, effect: effect(first), ...(concept ? { conceptKind: concept.kind, conceptChange: concept.change, concept: concept.data } : {}) }, variants, true);
    };
    opening(main, "opening", !!played);
    opening(better, "better");
    if (played && Number.isFinite(played.winBefore) && Number.isFinite(played.winAfter)) {
        const delta = played.winBefore - played.winAfter;
        if (delta >= 5)
            plain("evaluation", "endpoint", 100, { before: played.winBefore, after: played.winAfter }, `The engine's expected score drops from ${played.winBefore.toFixed(1)}% to ${played.winAfter.toFixed(1)}% after your move.`, `The engine measures the cost: ${played.winBefore.toFixed(1)}% expected score before your move, ${played.winAfter.toFixed(1)}% afterward.`, true);
    }
    const lineFacts = (steps: Step[], section: "main" | "better_line", endpoint: "endpoint" | "better_endpoint", label: string) => {
        if (!steps.length)
            return;
        const rest = steps.slice(1), end = steps.at(-1)!.after, scope = request.level === "beginner" ? `After these ${label === "the alternative line" ? "alternative " : ""}replies` : `At the end of ${label} (${steps.length} half-moves)`;
        for (const step of steps) {
            const primary = step.ply === 1 ? primaryConcept(step) : undefined;
            for (const c of concepts(step)) {
                if (c === primary)
                    continue;
                const phrase = (step.move.captured ? effect(step).replace(/^taking/,"takes")+" and " : step.move.flags.includes("check")&&!step.move.flags.includes("mate") ? "gives check and " : "") + conceptPhrase(c, request.level, root.turn);
                add(`concept_${c.kind}`, step.ply === 1 ? (section === "main" ? "opening" : "better") : section, scoreConcept(c, step), { conceptKind: c.kind, conceptChange: c.change, concept: c.data, fenBefore: step.before.fen(), fenAfter: step.after.fen(), uci: step.move.uci, ply: step.ply, newness: c.newness, weight: c.weight }, [[t(step.ply === 1 ? "The move " : `The line later reaches `), step.part, t(step.ply === 1 ? ` ${phrase}.` : `, which ${phrase}.`)]]);
            }
        }
        if (request.level === "beginner" && rest.length) {
            const parts: CoachingPart[] = [];
            rest.slice(0, 3).forEach((s, i) => {
                parts.push(t(i === 0 ? `${side(s.before.turn)} answers with ` : i === rest.length - 1 ? ", followed by " : ", then "), s.part);
                if (s.move.captured || s.move.flags.includes("check"))
                    parts.push(t(` (${effect(s)})`));
            });
            parts.push(t("."));
            add("short_line", section, 95, { path: steps.map(s => s.move.uci) }, [parts], true);
        }
        else
            for (const s of rest) {
                const { move: m, before, after } = s, who = side(before.turn), enemy = opposite(before.turn);
                const old = before.pieces().find(p => p.square === m.from)!;
                const data = { fenBefore: before.fen(), fenAfter: after.fen(), uci: m.uci, ply: s.ply, line: label };
                if (m.captured || m.flags.includes("check") || m.promotion) {
                    const action = m.flags.includes("mate") ? "ends the game in checkmate" : m.captured ? `takes the ${names[m.captured]}${m.flags.includes("check") ? " with check" : ""}` : m.promotion ? `promotes the pawn to a ${names[m.promotion]}` : "forces a response to check";
                    add(m.captured ? "capture" : "check", section, m.flags.includes("mate") ? 100 : m.captured ? 85 : 70, data, [[t(`In ${label}, `), s.part, t(` ${action}.`)], [t(`The important moment in ${label} is `), s.part, t(`: ${who} ${action}.`)]]);
                }
                if (before.legalMoves().length === 1)
                    add("only_legal", section, 90, data, [[t(`In ${label}, `), s.part, t(` is ${who}'s only legal move.`)], [t(`${who} has no choice at this point in ${label}: `), s.part, t(" is the only legal move.")]]);
                if (before.attackers(m.from, enemy).length && !after.attackers(m.to, enemy).length) {
                    add("escape", section, 80, { ...data, piece: old.type }, [[t(`In ${label}, `), s.part, t(` moves the ${names[old.type]} out of attack.`)], [t("Notice "), s.part, t(` in ${label}: the ${names[old.type]} escapes the attack.`)]]);
                }
                const targets = after.pieces().filter(p => p.color === enemy && after.attackers(p.square, before.turn).includes(m.to) && !before.attackers(p.square, before.turn).includes(m.from));
                if (targets.length) {
                    const target = targets[0]!;
                    add("attack_created", section, 55, { ...data, target: target.square }, [[t(`In ${label}, `), s.part, t(` adds an attack on the ${names[target.type]} on ${target.square}.`)], [t("Watch "), s.part, t(` in ${label}: it attacks the ${names[target.type]} on ${target.square}.`)]]);
                }
            }
        const status = end.status();
        plain("material", endpoint, 100, { fen: end.fen(), root: root.material(), end: end.material(), plies: steps.length }, `${scope}, ${materialText(root, end)}.`, `${scope}, ${materialText(root, end)}.`, true);
        if (status.checkmate || status.stalemate)
            plain("terminal", endpoint, 100, { fen: end.fen(), ...status }, `${scope}, ${status.checkmate ? `${side(end.turn)} is checkmated` : "the board is stalemate"}.`, `${scope}, the line ends in ${status.checkmate ? "checkmate" : "stalemate"}.`, true);
        else if (status.check)
            plain("check", endpoint, 95, { fen: end.fen() }, `${scope}, ${side(end.turn)} is in check.`, `${scope}, ${side(end.turn)} must answer check.`);
        for (const f of [...safe("hanging",()=>hangingFacts(end)), ...safe("trapped",()=>trappedFacts(end)), ...safe("king_safety",()=>kingSafetyFacts(end)), ...safe("pawn_structure",()=>structureFacts(end))]) {
            const data = { fen: end.fen(), ...f.data, side: f.side, plies: steps.length }, who = side(f.side);
            let a = "", b = "", priority = f.salience;
            if (f.type === "hanging") {
                a = f.data.defenders.length ? `${who}'s ${names[f.data.piece]} on ${f.data.square} can lose ${f.data.seeGain} material points in exchanges` : `${who}'s ${names[f.data.piece]} on ${f.data.square} is attacked and undefended`;
                b = a;
            }
            if (f.type === "trapped") {
                a = `${who}'s ${names[f.data.piece]} on ${f.data.square} has no material-safe escape`;
                b = `${who}'s ${names[f.data.piece]} on ${f.data.square} cannot move away without losing material`;
            }
            if (f.type === "king_safety" && f.data.attackers.length) {
                a = `${f.data.attackers.length} enemy ${f.data.attackers.length === 1 ? "piece attacks" : "pieces attack"} squares in ${who}'s king zone, with ${f.data.shield.length} shield pawns remaining`;
                b = `${who}'s king has ${f.data.shield.length} shield pawns; ${f.data.attackers.length} enemy ${f.data.attackers.length === 1 ? "piece reaches" : "pieces reach"} its surrounding zone`;
                priority = 35;
            }
            if (f.type === "pawn_structure" && ["passed", "isolated", "doubled"].includes(f.data.type)) {
                const loc = f.squares.join(" and ");
                a = `${who} has ${f.squares.length > 1 ? f.data.type + " pawns" : "a " + f.data.type + " pawn"} on ${loc}`;
                b = f.data.type === "passed" ? `${who}'s pawn on ${loc} has no enemy pawn ahead on its own or adjacent files` : a;
                priority = f.data.type === "passed" ? 45 : 20;
            }
            if (f.type === "activity") {
                const kind = f.data.kind;
                if (kind === "open_file" || kind === "semi_open_file") {
                    a = `${who}'s rook on ${f.data.square} has ${kind === "open_file" ? "an open" : "a semi-open"} file`;
                    b = `the ${f.data.square[0]}-file is ${kind === "open_file" ? "open" : "semi-open"} for ${who}'s rook on ${f.data.square}`;
                }
                else if (kind === "outpost") {
                    a = `${who}'s knight on ${f.data.square} occupies a pawn-supported outpost`;
                    b = `${who}'s knight has a pawn-supported outpost on ${f.data.square}`;
                }
                else {
                    a = `${who}'s rook on ${f.data.square} is on the seventh rank`;
                    b = a;
                }
            }
            if (f.type === "development" && f.data.undeveloped.length) {
                a = `${who} still has ${f.data.undeveloped.length} minor pieces on their starting squares`;
                b = `${f.data.undeveloped.length} of ${who}'s minor pieces are still on their starting squares`;
                priority = 15;
            }
            if (a)
                plain(f.type, endpoint, priority, data, `${a[0]!.toUpperCase() + a.slice(1)}.`, `${b[0]!.toUpperCase() + b.slice(1)}.`);
        }
        // Geometric attacks are not claims that a capture wins material.
        for (const piece of end.pieces().filter(p => p.type !== "k" && end.attackers(p.square, opposite(p.color)).length).slice(0, 4))
            plain("attacked", endpoint, 25, { fen: end.fen(), piece }, `${side(piece.color)}'s ${names[piece.type]} on ${piece.square} is attacked.`, `${side(piece.color)}'s ${names[piece.type]} on ${piece.square} is under attack.`);
    };
    lineFacts(main, "main", "endpoint", played ? "the reply line" : "the main line");
    lineFacts(better, "better_line", "better_endpoint", "the alternative line");
    // Selection changes emphasis, never removes the concrete tactical explanation.
    for (const section of ["main", "better_line"] as const) {
        const key = plan.facts.filter(f => f.section === section && !f.required).sort((a, b) => b.priority - a.priority || Number(a.data.ply ?? 0) - Number(b.data.ply ?? 0))[0];
        if (key && request.level !== "beginner")
            key.required = true;
    }
    const first = better[0] ?? main[0];
    if (first) {
        const capture = better[0]?.move.captured, escape = plan.facts.find(f => f.kind === "escape" && f.section === "main" && f.data.ply === 2 && typeof f.data.uci === "string" && f.data.uci.slice(0, 2) === better[0]?.move.to);
        const a = capture && escape && escape.data.piece === capture ? `Takeaway: taking the ${names[capture]} immediately avoids giving it time to escape.` : better.length ? "Takeaway: compare the material and threats left by your move with the alternative's endpoint." : "Takeaway: judge this move by the material and piece activity left at the end of its line.";
        const b = capture && escape && escape.data.piece === capture ? `Before attacking the ${names[capture]}, check whether you can simply take it now.` : better.length ? "Before committing, compare the two resulting boards, especially material and attacked pieces." : "Follow the line to its endpoint, then check material and which pieces are under attack.";
        plain("lesson", "takeaway", 100, { uci: first.move.uci, captured: capture ?? null }, a, b, true);
    }
    else
        plain("unavailable", "takeaway", 100, {}, "There is no legal supplied continuation to explain.", "No replayable continuation was supplied for this position.", true);
    return plan;
}
