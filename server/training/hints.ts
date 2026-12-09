import { SOCRATIC_SCORE_CAPS } from "../../shared/constants";
import { moveAccuracy } from "../../shared/winprob";
import { AppError } from "../../shared/errors";
import type { Claim, EvidencePacket, SocraticHint } from "../../shared/types";
import { Position } from "../chess/position";
import { verificationContext } from "../facts/narration";
import { verifyClaims } from "../narrator/verify";

function verified(packet: EvidencePacket, claim: Pick<Claim, "type" | "params">) {
  return verifyClaims([{ ...claim, id: "hint", at: "root", text: "", squares: [], arrows: [], status: "dropped" } as Claim], verificationContext(packet))[0]?.status === "verified";
}
export function nextHint(packet: EvidencePacket, level: number): SocraticHint {
  const position = Position.fromStrictFen(packet.position.fen);
  const candidate = packet.lines.find(l => l.rank === 1)?.move;
  const best = position.legalMoves().find(move => move.uci === candidate?.uci);
  if (!best || !verified(packet, { type: "best_move", params: { move: best.uci } })) throw new AppError("bad_request", "No verified engine answer is available for this position");
  let hint: SocraticHint;
  if (level === 1) {
    const facts = [...packet.facts.w, ...packet.facts.b];
    const hanging = facts.find(f => f.type === "hanging" && f.side === position.turn && verified(packet, { type: "hangs", params: { square: f.data.square, color: f.side } }));
    const threat = packet.threats.threatBefore;
    let mateThreat = false;
    if (threat.real && threat.fen && threat.threatMove && verified(packet, { type: "threatens", params: { move: threat.threatMove.uci } })) {
      mateThreat = Position.fromStrictFen(threat.fen).play(threat.threatMove.uci).status().checkmate;
    }
    const fork = facts.find(f => f.type === "fork" && f.side === position.turn && f.data.move.uci === best.uci && verified(packet, { type: "forks", params: { move: best.uci, targets: f.data.targets } }));
    const theme = mateThreat ? "mate_threat" : hanging ? "hanging" : verified(packet, { type: "gives_check", params: { move: best.uci } }) ? "check" : fork ? "fork" : null;
    const text = theme === "mate_threat" ? "Your opponent threatens mate." : theme === "hanging" ? "Something of yours is hanging." : theme === "check" ? "Look for a check." : theme === "fork" ? "Look for a move that attacks two targets at once." : "Compare your pieces and your opponent's threats before choosing a move.";
    hint = { level, text, highlight: [], scoreCap: 90, claims: [theme ? { type: "theme", theme, status: "verified" } : { type: "principle", status: "principle" }] };
  } else if (level === 2) {
    hint = { level, text: `Consider the piece on ${best.from}.`, highlight: [best.from], scoreCap: 70, claims: [{ type: "origin", square: best.from, status: "verified" }] };
  } else if (level === 3) {
    const file = best.to[0] as "a" | "b" | "c" | "d" | "e" | "f" | "g" | "h";
    hint = { level, text: `Consider the ${file}-file.`, highlight: [], scoreCap: 50, claims: [{ type: "destination_file", file, status: "verified" }] };
  } else throw new AppError("bad_request", "All three hints have been used");
  // Check the entire public payload, including claim parameters and highlights.
  if (JSON.stringify(hint).toLowerCase().includes(best.to)) throw new Error("Hint would reveal the destination square");
  return hint;
}
export function socraticScore(loss: number, hintsUsed: number): number {
  if (!Number.isFinite(loss) || loss < 0 || loss > 100 || !Number.isInteger(hintsUsed) || hintsUsed < 0 || hintsUsed > 3) throw new AppError("bad_request", "Invalid Socratic score inputs");
  return Math.min(Math.round(moveAccuracy(loss)), SOCRATIC_SCORE_CAPS[hintsUsed]!);
}
