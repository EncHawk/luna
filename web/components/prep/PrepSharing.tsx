import { useEffect, useState } from "react";
import type { SharedPositionHit, SharedPositionsResult, VariationBranch, VariationGroup, VariationsResult } from "../../../shared/prep";
import { prepRequest } from "../../api/prep";
import { PreviewMove } from "../board/preview";
import { evalLabel } from "../EvalBar";

/** "1.c4 e5 2.Nc3" / "1...e5 2.Nc3" numbering for a SAN run that starts at `fen`. */
export function numberedSan(fen: string, sans: readonly string[]): string {
  const parts = fen.split(" "), first = Number(parts[5] ?? "1") || 1, white = parts[1] !== "b";
  return sans.map((san, index) => { const ply = index + (white ? 0 : 1); return ply % 2 === 0 ? `${first + ply / 2}.${san}` : index === 0 ? `${first}...${san}` : san; }).join(" ");
}
const KIND: Record<SharedPositionHit["kind"], string> = { "other-opening": "Different opening", "other-chapter": "Another chapter", "move-order": "Different move order" };

type Loaded = { shared: SharedPositionsResult | null; variations: VariationsResult | null; loading: boolean; error: string };
/**
 * Pure lookups (catalog + saved chapters + cached exploration results); the engine is never started from here.
 * Debounced, abort-guarded and keyed so a deeper engine line or a new exploration result refreshes it.
 */
export function useExploreLookups(chapterId: string | undefined, revision: number | undefined, path: readonly string[], pvLines: readonly (readonly string[])[], resultCount: number, enabled: boolean): Loaded {
  const [state, setState] = useState<Loaded>({ shared: null, variations: null, loading: false, error: "" });
  const key = `${chapterId}:${revision}:${path.join(".")}:${pvLines.map(line => line.join(".")).join("|")}:${resultCount}`;
  useEffect(() => {
    if (!enabled || !chapterId) { setState({ shared: null, variations: null, loading: false, error: "" }); return; }
    const controller = new AbortController();
    setState(old => ({ ...old, loading: true }));
    const timer = setTimeout(() => void (async () => {
      try {
        const [shared, variations] = await Promise.all([
          prepRequest<SharedPositionsResult>("shared-positions", { chapterId, path, pvLines }, "POST", controller.signal),
          prepRequest<VariationsResult>("variations", { chapterId, path }, "POST", controller.signal),
        ]);
        if (!controller.signal.aborted) setState({ shared, variations, loading: false, error: "" });
      } catch (error) { if (!controller.signal.aborted) setState(old => ({ ...old, loading: false, error: error instanceof Error ? error.message : "Lookup failed" })); }
    })(), 300);
    return () => { clearTimeout(timer); controller.abort(); };
  }, [key, enabled]);
  return state;
}

export function SharedPositionsSection({ hits, truncated, loading, error, busy, onNavigate, onOpenChapter, onAdd }: {
  hits: SharedPositionHit[]; truncated: boolean; loading: boolean; error: string; busy: boolean;
  onNavigate(path: string[]): void; onOpenChapter(target: NonNullable<SharedPositionHit["covered"]>): void; onAdd(hit: SharedPositionHit): void;
}) {
  return <section className="prep-sharing" aria-label="Transpositions and shared positions">
    <h3>Transpositions &amp; shared positions</h3>
    <p className="prep-sharing-note">Positions in this chapter, your explored positions and the engine lines that other openings or chapters also reach. Hover to replay the other move order; nothing is added until you press Add to study.</p>
    {error && <p role="alert" className="error">{error}</p>}
    {!hits.length && <p role="status">{loading ? "Looking for shared positions…" : "No other opening or chapter reaches the positions checked so far."}</p>}
    <ul className="prep-hit-list">{hits.map(hit => <li key={hit.id} className="prep-hit" data-kind={hit.kind}>
      <PreviewMove as="button" className="prep-hit-main" target={hit.preview} onClick={() => { if (hit.found.inChapter) onNavigate(hit.found.path); else if (hit.covered) onOpenChapter(hit.covered); }}>
        <strong>{KIND[hit.kind]}</strong> After {numberedSan(hit.route.initialFen, hit.route.san) || "the start"} ({hit.found.label}) this position also arises from <em>{hit.other.name}{hit.other.eco ? ` (${hit.other.eco})` : ""}</em> via {numberedSan(hit.other.initialFen, hit.other.san)}.
      </PreviewMove>
      <p className="prep-hit-detail">{hit.covered ? <>Covered in <button className="link-button" disabled={busy} onClick={() => onOpenChapter(hit.covered!)}>{hit.covered.chapterTitle}</button>. </> : "Not covered by any of your chapters. "}
        {hit.uncovered.length ? <>Uncovered continuations: {hit.uncovered.map(move => move.san).join(", ")}.</> : "No uncovered continuations in the catalog."}</p>
      <div className="button-row"><button disabled={busy} aria-label={`Add to study: ${hit.other.name} order`} onClick={() => onAdd(hit)}>Add to study</button></div>
    </li>)}</ul>
    {truncated && <p>Showing the most useful hits only.</p>}
  </section>;
}

const SOURCE: Record<VariationBranch["source"], string> = { study: "Your study", book: "Book", engine: "Engine" };
export function VariationsSection({ groups, truncated, loading, busy, onNavigate, onAdd }: {
  groups: VariationGroup[]; truncated: boolean; loading: boolean; busy: boolean;
  onNavigate(path: string[]): void; onAdd(group: VariationGroup, branch: VariationBranch): void;
}) {
  return <section className="prep-sharing" aria-label="Where the variations lead">
    <h3>Where the variations lead</h3>
    <p className="prep-sharing-note">Each choice is followed to the position it reaches (up to 16 plies). “Only here” lists what its sibling choices never reach. Hover to replay it on the mini-board.</p>
    {!groups.length && <p role="status">{loading ? "Following the variations…" : "No branching choices from here yet: add variations, or explore to collect engine alternatives."}</p>}
    {groups.map(group => <div key={group.id} className="prep-variation-group">
      <h4>Choices {group.after}</h4>
      <ul className="prep-branch-list">{group.branches.map(branch => <li key={branch.id} className="prep-branch" data-source={branch.source}>
        <PreviewMove as="button" className="prep-branch-main" target={{ ...branch.preview, ...(branch.score ? { evalLabel: `${evalLabel(branch.score)}${branch.depth ? ` · d${branch.depth}` : ""}` } : {}) }}
          onClick={() => { if (branch.source === "study") onNavigate([...group.path, branch.first.uci]); }}>
          <strong>{branch.first.san}</strong>{branch.instead ? ` instead of ${branch.instead.san}` : " (main choice)"} → {branch.end.summary}
        </PreviewMove>
        <p className="prep-branch-detail">{SOURCE[branch.source]} · {branch.line.san.length} plies{branch.score ? ` · ${evalLabel(branch.score)}` : ""}
          {branch.unique.length ? <> · Only here: {branch.unique.join(", ").replace(/phase:/g, "phase ")}</> : null}
          {branch.alsoVia.length ? <> · Also reached via {branch.alsoVia.map(item => item.san).join(", ")}</> : null}
          {branch.namedAs ? <> · Named: {branch.namedAs}</> : null}</p>
        {branch.source !== "study" && <div className="button-row"><button disabled={busy} aria-label={`Add branch ${branch.first.san} to study`} onClick={() => onAdd(group, branch)}>Add to study</button></div>}
      </li>)}</ul>
    </div>)}
    {truncated && <p>Showing the first divergence points only.</p>}
  </section>;
}
