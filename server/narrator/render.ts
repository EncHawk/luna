import { z } from "zod";
import type { CoachingPlan, CoachingSection, FactSelection } from "../../shared/coaching";
import type { MoveRef } from "../../shared/types";
import { levels, wordCount } from "./limits";
const sections: CoachingSection[] = ["opening", "main", "endpoint", "better", "better_line", "better_endpoint", "takeaway"];
const caps = (plan: CoachingPlan): Record<CoachingSection, number> => ({ opening: 1, main: plan.level === "beginner" ? 0 : 2, endpoint: plan.level === "advanced" ? 2 : 1, better: 0, better_line: plan.level === "advanced" ? 2 : 1, better_endpoint: 1, takeaway: 0 });
const moveKey = (fact: CoachingPlan["facts"][number]) => typeof fact.data.uci === "string" && typeof fact.data.fenBefore === "string" ? `${fact.data.fenBefore}:${fact.data.uci}` : typeof fact.data.uci === "string" && typeof fact.data.fen === "string" ? `${fact.data.fen}:${fact.data.uci}` : null;
export function codeSelection(plan: CoachingPlan): FactSelection {
    const limits = caps(plan), factIds: string[] = [], moves = new Set(plan.facts.filter(f => f.required).map(moveKey).filter(Boolean));
    for (const section of sections)
        for (const f of plan.facts.filter(f => !f.required && f.section === section).sort((a, b) => b.priority - a.priority || a.id.localeCompare(b.id))) {
            const key = moveKey(f);
            if (limits[section] <= 0 || key && moves.has(key))
                continue;
            factIds.push(f.id);
            limits[section]--;
            if (key)
                moves.add(key);
        }
    return { factIds };
}
/** Schema + membership only. No model English is accepted or interpreted. */
export function selectionSchema(plan: CoachingPlan) {
    const ids = plan.facts.filter(f => !f.required).map(f => f.id);
    return { type: "object", properties: { factIds: { type: "array", items: { type: "string", ...(ids.length ? { enum: ids } : {}) }, maxItems: ids.length ? 10 : 0, uniqueItems: true } }, required: ["factIds"], additionalProperties: false };
}
export function checkSelection(text: string, plan: CoachingPlan): {
    ok: boolean;
    flagged: string[];
    selection?: FactSelection;
} {
    try {
        if (text.length > 16000)
            throw new Error("Selection too large");
        const parsed = z.object({ factIds: z.array(z.string()).max(10) }).strict().parse(JSON.parse(text));
        if (new Set(parsed.factIds).size !== parsed.factIds.length)
            throw new Error("Duplicate fact ID");
        const ids = new Set(plan.facts.filter(f => !f.required).map(f => f.id));
        for (const id of parsed.factIds)
            if (!ids.has(id))
                throw new Error(`Unknown or non-selectable fact ID: ${id}`);
        return { ok: true, flagged: [], selection: parsed };
    }
    catch (error) {
        return { ok: false, flagged: [error instanceof Error ? error.message : String(error)] };
    }
}
/** All callers supply a plan built by VerificationContext.coachingPlan(packet, request).
 * Selection only ranks optional facts within fixed sections. Required facts survive
 * every selection/budget. Move offsets are written with the text, never inferred. */
export function renderCoachingPlan(plan: CoachingPlan, selection: FactSelection = codeSelection(plan)) {
    const checked = checkSelection(JSON.stringify(selection), plan);
    if (!checked.ok)
        throw new Error(checked.flagged.join("; "));
    const variant = (id: string) => {
        let hash = 0;
        for (const c of plan.fen + id)
            hash = (Math.imul(hash, 31) + c.charCodeAt(0)) >>> 0;
        return hash;
    };
    const parts = (f: CoachingPlan["facts"][number]) => f.variants[variant(f.id) % f.variants.length]!;
    const sentence = (f: CoachingPlan["facts"][number]) => parts(f).map(p => p.text).join("");
    const chosen = new Set(plan.facts.filter(f => f.required).map(f => f.id)), limits = caps(plan);
    let words = plan.facts.filter(f => f.required).reduce((n, f) => n + wordCount(sentence(f)), 0);
    const moves = new Set(plan.facts.filter(f => f.required).map(moveKey).filter(Boolean));
    for (const id of selection.factIds) {
        const f = plan.facts.find(f => f.id === id)!;
        const key = moveKey(f);
        if (key && moves.has(key))
            continue;
        const count = wordCount(sentence(f));
        if (limits[f.section] > 0 && words + count <= levels[plan.level].words) {
            chosen.add(id);
            limits[f.section]--;
            words += count;
            if (key)
                moves.add(key);
        }
    }
    const facts = sections.flatMap(section => {
        const required = plan.facts.filter(f => f.section === section && f.required);
        const optional = selection.factIds.map(id => plan.facts.find(f => f.id === id)!).filter(f => f.section === section && chosen.has(f.id));
        const facts = [...required, ...optional];
        if (section === "main" || section === "better_line")
            facts.sort((a, b) => Number(a.data.ply ?? 0) - Number(b.data.ply ?? 0));
        return facts;
    });
    let text = "";
    const moveRefs: MoveRef[] = [];
    for (const f of facts) {
        if (text)
            text += " ";
        for (const p of parts(f)) {
            const start = text.length;
            text += p.text;
            if (p.move)
                moveRefs.push({ ...p.move, id: `move-${moveRefs.length + 1}`, start, end: text.length });
        }
    }
    return { text, moveRefs, factIds: facts.map(f => f.id) };
}
export function scriptCopyRatio(text: string, template: string) { const split = (s: string) => s.split(/(?<=[.!?])\s+/).filter(Boolean), sentences = split(text), source = new Set(split(template)); return sentences.length ? sentences.filter(s => source.has(s)).length / sentences.length : 0; }

export type CoachingGap = { reason: string; detector?: string };
/** Live recovery boundary. Dataset generation retains the raw renderer for reproducible targets. */
export function renderCode(context: Pick<import("../facts/narration").VerificationContext, "coachingPlan" | "fallbackPlan">, request: import("../../shared/types").ExplainRequest) {
    const gaps: CoachingGap[] = [];
    let plan: CoachingPlan | undefined;
    try {
        plan = context.coachingPlan(request);
        gaps.push(...plan.gaps ?? []);
        if (!plan.facts.some(f => typeof f.data.conceptKind === "string")) gaps.push({ reason: "empty_concepts" });
        else {
            const rendered = renderCoachingPlan(plan);
            if (rendered.text.trim() && wordCount(rendered.text) <= levels[plan.level].words) return { plan, rendered, gaps, fallback: false };
            gaps.push({ reason: rendered.text.trim() ? "section_budget" : "empty_render" });
        }
    } catch { gaps.push({ reason: plan ? "render_failure" : "builder_failure" }); }
    // Independent assembly: no concept detectors, ranking, selection or optional budget logic.
    const fallback = context.fallbackPlan(request);
    let text = ""; const moveRefs: MoveRef[] = [];
    for (const fact of fallback.facts) {
        if (text) text += " ";
        for (const part of fact.variants[0] ?? []) {
            const start = text.length; text += part.text;
            if (part.move) moveRefs.push({ ...part.move, id: `move-${moveRefs.length + 1}`, start, end: text.length });
        }
    }
    return { plan: fallback, rendered: { text, moveRefs, factIds: fallback.facts.map(f => f.id) }, gaps, fallback: true };
}
