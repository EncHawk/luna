import type { Claim, EvidencePacket, ExplainRequest, Level } from "../../shared/types";
import type { VerificationContext } from "../facts/narration";
import { renderCoachingPlan } from "./render";
export { levels, wordCount } from "./limits";
export function renderTemplateNarration(packet: EvidencePacket, level: Level, _claims: Claim[], request: ExplainRequest | undefined, context: VerificationContext) {
    return renderCoachingPlan(context.coachingPlan({ ...request, fen: packet.position.fen, level, type: request?.type ?? "why_best" })).text;
}
