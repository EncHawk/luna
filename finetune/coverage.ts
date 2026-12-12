import type { Example } from "./core";
import { factsFor } from "./core";
import { conceptKinds } from "../server/facts/concepts";
import { checkSelection, renderCoachingPlan } from "../server/narrator/render";
export function conceptCoverage(examples: Example[], minimum = 30) {
    const required=new Set<string>(conceptKinds), kinds = new Set<string>(conceptKinds), candidates = new Map<string, number>(), selected = new Map<string, number>();
    const byLevel: Record<string, Record<string, number>> = {}, byPhase: Record<string, Record<string, number>> = {};
    for (const e of examples) {
        const { plan } = factsFor(e.packet, e.request), checked = checkSelection(e.messages.at(-1)!.content, plan);
        if (!checked.ok)
            throw new Error(`Invalid coverage target: ${e.id}`);
        const output = renderCoachingPlan(plan, checked.selection), used = new Set(output.factIds), present = new Set<string>(), emphasized = new Set<string>();
        for (const f of plan.facts) {
            const kind = f.data.conceptKind;
            if (typeof kind !== "string")
                continue;
            kinds.add(kind);
            present.add(kind);
            if (used.has(f.id))
                emphasized.add(kind);
        }
        for (const kind of present) {
            candidates.set(kind, (candidates.get(kind) ?? 0) + 1);
            (byLevel[e.request.level] ??= {})[kind] = ((byLevel[e.request.level] ?? {})[kind] ?? 0) + 1;
            const phase = e.packet.position.phase;
            (byPhase[phase] ??= {})[kind] = ((byPhase[phase] ?? {})[kind] ?? 0) + 1;
        }
        for (const kind of emphasized)
            selected.set(kind, (selected.get(kind) ?? 0) + 1);
    }
    const concepts = [...kinds].sort().map(kind => ({ kind, required:required.has(kind), candidateExamples: candidates.get(kind) ?? 0, emphasizedExamples: selected.get(kind) ?? 0, meetsMinimum: (candidates.get(kind) ?? 0) >= minimum }));
    return { examples: examples.length, minimum, allMeetMinimum: concepts.filter(c=>c.required).every(c => c.meetsMinimum), concepts, byLevel, byPhase, note: "Counts are distinct example rows with the concept available versus actually rendered from target selection, including required concept introductions. They are not independent game-family counts or quality labels." };
}
