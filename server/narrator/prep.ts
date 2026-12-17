import type { EvidencePacket } from "../../shared/types";
import type { PrepNarration } from "../../shared/openings";
import type { VerificationContext } from "../facts/narration";
import { renderCode } from "./render";
/** Same code renderer as Analyze; no model prose or English claim parser. */
export function prepWalkthrough(packet: EvidencePacket, context: VerificationContext): PrepNarration {
    return renderCode(context, { fen: packet.position.fen, type: packet.playedMove ? "why_mistake" : "why_best", level: "advanced" }).rendered;
}
export function prepAlternative(packet: EvidencePacket, rank: number, makeContext: (packet: EvidencePacket) => VerificationContext): PrepNarration {
    const line = packet.lines.find(l => l.rank === rank);
    if (!line)
        throw new Error("Missing alternative evidence");
    const { playedMove: _played, ...root } = packet, evidence = { ...root, lines: [line] };
    return renderCode(makeContext(evidence), { fen: evidence.position.fen, type: "why_best", level: "advanced" }).rendered;
}
