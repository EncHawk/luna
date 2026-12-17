import type { Claim, EvidencePacket, ExplainRequest, Level } from "../../shared/types";
import type { VerificationContext } from "../facts/narration";
import { renderCode } from "./render";
export { levels, wordCount } from "./limits";
export function renderTemplateNarration(packet: EvidencePacket, level: Level, _claims: Claim[], request: ExplainRequest | undefined, context: VerificationContext) {
    return renderCode(context, { ...request, fen: packet.position.fen, level, type: request?.type ?? "why_best" }).rendered.text;
}
