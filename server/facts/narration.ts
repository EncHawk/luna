import type { Claim, EvidencePacket, Fact, Square } from "../../shared/types";
import { Position } from "../chess/position";
import { attacks } from "../chess/attacks";
import { computeFacts } from "./index";
import { hangingFacts, trappedFacts } from "./hanging";
import { lineFacts, moveTactics } from "./tactics";
import { structureFacts } from "./structure";
import { classifyMove } from "./classify";
import { forSide } from "../../shared/winprob";

import { coachingFacts, movePurpose, walkLine, lineOutcome, afterMoveFen } from "./coaching";
import { boardContext } from "./board-context";
import { boardProseChecker, walkthroughCovered } from "./board-prose";
import { buildMoveRefs } from "./move-refs";
export interface VerificationContext {
  boardContext: (plies: number, lineCount: number) => string;
  boardProse: () => ((sentence: string) => boolean | null) & { atRoot: () => boolean };
  walkthroughCovered: (text: string, assessing: boolean, plies: number) => boolean;
  coachingFacts: (claims: Claim[]) => string[];
  movePurpose: typeof movePurpose;
  walkLine: typeof walkLine;
  lineOutcome: typeof lineOutcome;
  afterMoveFen: typeof afterMoveFen;
  moveRefs: (text: string) => ReturnType<typeof buildMoveRefs>;
  verify(claim: Claim): { text: string; squares: Square[]; arrows: Claim["arrows"] } | null }
const same = (a: unknown, b: unknown) => JSON.stringify(a) === JSON.stringify(b);
const pieceNames: Record<string, string> = { P: "pawn", N: "knight", B: "bishop", R: "rook", Q: "queen", K: "king" };
export const fullPieceNames = (text: string) => text.replace(/\b([PNBRQK]) on\b/g, (_, p: string) => `${pieceNames[p]} on`);

// Recompute from positions, not from the packet's fact list or its text.
export function verificationContext(packet: EvidencePacket): VerificationContext {
  const root = Position.fromStrictFen(packet.position.fen), positions = new Map<string, Position>([["root", root]]);
  const getPosition = (at: string): Position => {
    const cached = positions.get(at); if (cached) return cached;
    let position = root;
    if (at === "after_played" && packet.playedMove) position = root.play(packet.playedMove.move.uci);
    else {
      const match = /^L([1-5])@(0|[1-9]|1[0-2])$/.exec(at);
      if (!match) throw new Error("Invalid position reference");
      const line = packet.lines.find(l => l.rank === Number(match[1]));
      if (!line || Number(match[2]) > line.pvUci.length) throw new Error("Missing PV ply");
      for (const move of line.pvUci.slice(0, Number(match[2]))) position = position.play(move);
    }
    positions.set(at, position); return position;
  };
  const freshFacts = new Map<string, Fact[]>();
  const boardBlocks = new Map<string, string>();
  const factsAt = (at: string) => {
    if (!freshFacts.has(at)) freshFacts.set(at, computeFacts(getPosition(at), at === "root" ? {
      fen: root.fen(), depth: packet.meta.depth, multipv: packet.meta.multipv, engine: packet.meta.engine,
      terminal: root.status().checkmate ? "checkmate" : root.status().stalemate ? "stalemate" : null, winner: null,
      score: packet.eval, evidence: null, lines: packet.lines.map(l => ({ ...l, depth: packet.meta.depth })),
    } : undefined, at === "root" ? packet.threats : undefined));
    return freshFacts.get(at)!;
  };
  return { boardContext: (plies, lines) => { const key = `${plies}:${lines}`; if (!boardBlocks.has(key)) boardBlocks.set(key, boardContext(packet, plies, lines)); return boardBlocks.get(key)!; }, boardProse: () => boardProseChecker(packet), walkthroughCovered: (text, assessing, plies) => walkthroughCovered(text, packet, assessing, plies), coachingFacts: claims => coachingFacts(packet, claims), movePurpose, walkLine, lineOutcome, afterMoveFen, moveRefs: text => buildMoveRefs(text, packet), verify(claim) {
    try {
      const p = getPosition(claim.at), pieces = p.pieces();
      let valid = false, text = "", squares: Square[] = [], arrows: Claim["arrows"] = [];
      const moveText = (uci: string) => p.legalMoves().find(m => m.uci === uci);
      switch (claim.type) {
        case "human_move": {
          const human = packet.humanlike, top = human?.moves[0], move = moveText(claim.params.move);
          valid = claim.at === "root" && !!move && top?.uci === move.uci && human?.rating === claim.params.rating && top?.prob === claim.params.prob;
          text = `At rating ${human?.rating}, Maia assigns ${move?.san} ${top?.prob.toFixed(2)} percent probability.`;
          if (move) { squares = [move.from, move.to]; arrows = [{ from: move.from, to: move.to }]; } break;
        }
        case "played_move": {
          const played = packet.playedMove, move = moveText(claim.params.move);
          const rank = packet.lines.find(l => l.move.uci === move?.uci)?.rank;
          const [first, second] = packet.lines;
          const only = !!first && !!second && forSide(first.score, p.turn).winPct - forSide(second.score, p.turn).winPct >= 15;
          valid = claim.at === "root" && !!move && played?.move.uci === move.uci;
          const classification = played ? classifyMove(Math.max(0, played.winBefore - played.winAfter), rank === 1, only) : "good";
          text = `${packet.humanlike?.moves[0]?.uci === move?.uci ? "The human-likely move" : "Your move"} ${move?.san} is classified as ${classification.replaceAll("_", " ")}.`;
          if (move) { squares = [move.from, move.to]; arrows = [{ from: move.from, to: move.to }]; } break;
        }
        case "compare_moves": {
          const lines = claim.params.moves.map(uci => packet.lines.find(l => l.move.uci === uci));
          const [a, b] = lines;
          valid = claim.at === "root" && !!a && !!b && a.move.uci !== b.move.uci && !!moveText(a.move.uci) && !!moveText(b.move.uci);
          if (a && b) {
            const difference = forSide(a.score, p.turn).winPct - forSide(b.score, p.turn).winPct;
            text = Math.abs(difference) < .01 ? `The engine gives ${a.move.san} and ${b.move.san} the same expected score.`
              : `The engine prefers ${difference > 0 ? a.move.san : b.move.san} to ${difference > 0 ? b.move.san : a.move.san} by expected score.`;
            squares = [a.move.from, a.move.to, b.move.from, b.move.to];
            arrows = [a, b].map(l => ({ from: l.move.from, to: l.move.to }));
          } break;
        }
        case "best_move": {
          const move = moveText(claim.params.move);
          valid = claim.at === "root" && !!move && packet.lines.find(l => l.rank === 1)?.move.uci === move.uci;
          text = `${move?.san} is the engine's first choice.`; if (move) { squares = [move.from, move.to]; arrows = [{ from: move.from, to: move.to }]; } break;
        }
        case "hangs": {
          const f = hangingFacts(p).find(f => f.type === "hanging" && f.side === claim.params.color && f.data.square === claim.params.square);
          valid = !!f; text = f?.text ?? ""; squares = [claim.params.square]; break;
        }
        case "attacks": case "defends": {
          const { from, to } = claim.params, a = pieces.find(p => p.square === from), b = pieces.find(p => p.square === to);
          valid = !!a && !!b && (claim.type === "defends" ? a.color === b.color : a.color !== b.color) && attacks(pieces, from, to);
          text = `The ${pieceNames[a?.type.toUpperCase() ?? ""]} on ${from} ${claim.type === "defends" ? "guards" : "attacks"} the ${pieceNames[b?.type.toUpperCase() ?? ""]} on ${to}.`;
          squares = [from, to]; arrows = [{ from, to }]; break;
        }
        case "pins": {
          const f = lineFacts(p).find(f => f.type === "pin" && f.data.pinner === claim.params.pinner && f.data.pinned === claim.params.pinned && f.data.target === claim.params.target);
          valid = !!f; text = f?.text ?? ""; squares = f?.squares ?? []; break;
        }
        case "forks": {
          const f = moveTactics(p).find(f => f.type === "fork" && f.side === p.turn && f.data.move.uci === claim.params.move && same([...f.data.targets].sort(), [...claim.params.targets].sort()));
          valid = !!f; text = f?.text ?? ""; squares = f?.squares ?? []; break;
        }
        case "trapped": {
          const f = trappedFacts(p).find(f => f.type === "trapped" && f.data.square === claim.params.square);
          valid = !!f; text = f?.text ?? ""; squares = [claim.params.square]; break;
        }
        case "gives_check": {
          const m = moveText(claim.params.move); valid = !!m?.flags.includes("check"); text = `${m?.san} gives check.`;
          if (m) { squares = [m.from, m.to]; arrows = [{ from: m.from, to: m.to }]; } break;
        }
        case "is_mate": {
          const { line, plies } = claim.params, l = packet.lines.find(l => l.rank === line);
          valid = Number.isInteger(plies) && plies > 0 && !!l && plies <= l.pvUci.length && getPosition(`L${line}@${plies}`).status().checkmate;
          text = `The line ${l?.pvSan.slice(0, plies).join(" ")} ends in checkmate.`; break;
        }
        case "wins_material": {
          const { line, ply, amount, side } = claim.params;
          const end = getPosition(`L${line}@${ply}`);
          valid = Number.isInteger(ply) && ply > 0 && amount > 0 && Number.isFinite(amount) && (end.material().balance - root.material().balance) * (side === "w" ? 1 : -1) >= amount;
          text = `${side === "w" ? "White" : "Black"} gains at least ${amount} pawns of material along line ${line}.`; break;
        }
        case "threatens": {
          const t = [claim.at === "after_played" ? packet.threats.threatAfter : packet.threats.threatBefore].find(t => t.real && t.threatMove?.uci === claim.params.move);
          // Probe identity is engine evidence; replay independently validates the move and SAN.
          const m = t?.fen ? Position.fromStrictFen(t.fen).legalMoves().find(m => m.uci === claim.params.move) : undefined;
          valid = !!m; text = `${t?.kind === "after" ? "Your move creates the threat" : "The opponent threatens"} ${m?.san}.`; if (m) { squares = [m.from, m.to]; arrows = [{ from: m.from, to: m.to }]; } break;
        }
        case "refutes": {
          const played = packet.playedMove, r = played?.facts.refutation;
          const reply = played ? root.play(played.move.uci).legalMoves().find(m => m.uci === claim.params.reply) : undefined;
          valid = played?.move.uci === claim.params.played && r?.move.uci === claim.params.reply && !!reply;
          text = `${played?.move.san} allows ${reply?.san}.`; if (reply) squares = [reply.from, reply.to]; break;
        }
        case "eval_swing": {
          const m = packet.playedMove;
          valid = !!m && Number.isFinite(claim.params.before) && Number.isFinite(claim.params.after) && Math.abs(m.winBefore - claim.params.before) <= 2 && Math.abs(m.winAfter - claim.params.after) <= 2;
          text = `Your expected score changes from ${m?.winBefore.toFixed(1)}% to ${m?.winAfter.toFixed(1)}%.`; break;
        }
        case "passed_pawn": {
          const f = structureFacts(p).find(f => f.type === "pawn_structure" && f.data.type === "passed" && f.squares.includes(claim.params.square));
          valid = !!f; text = f?.text ?? ""; squares = [claim.params.square]; break;
        }
        case "position_fact": {
          const source = claim.params.fact;
          const f = factsAt(claim.at).find(f => f.type === source.type && f.side === source.side && same(f.data, source.data));
          valid = !!f; text = f?.text ?? ""; squares = f?.squares ?? []; break;
        }
        case "principle": return null;
      }
      return valid ? { text: fullPieceNames(text), squares, arrows } : null;
    } catch { return null; }
  } };
}
