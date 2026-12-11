import { useMemo, useState } from "react";
import type { Chapter, ExploreOptions, PrepMemory, PrepShape } from "../../../shared/prep";
import type { Color, MoveRef } from "../../../shared/types";
import { MOVE_NAGS, NAG_NAMES, nagGlyph } from "../../../shared/move-tree";
import { MoveText } from "../MoveText";
import { MoveRefDelegate } from "../board/MoveRefDelegate";
import "../NarrationPanel.css";
export function PrepNarration({ text, moveRefs, orientation }: { text: string; moveRefs: MoveRef[]; orientation: Color }) {
  return <MoveRefDelegate moveRefs={moveRefs} orientation={orientation}><p className="narration-text"><MoveText text={text} moveRefs={moveRefs} /></p></MoveRefDelegate>;
}
export function ExploreFields({ value, onChange, disabled }: { value: ExploreOptions; onChange(value: ExploreOptions): void; disabled: boolean }) {
  const fields: { key: keyof ExploreOptions; label: string; min: number; max: number; step?: number }[] = [
    { key: "depth", label: "Target depth (depth mode)", min: 8, max: 30 }, { key: "multipv", label: "Engine candidate lines", min: 2, max: 5 },
    { key: "movetime", label: "Milliseconds per search (0 = depth mode)", min: 0, max: 30000, step: 100 }, { key: "nodes", label: "Nodes per search (0 = no node cap)", min: 0, max: 100000000, step: 1000 },
    { key: "maxPositions", label: "Maximum explored positions", min: 1, max: 32 }, { key: "maxPlies", label: "Maximum new plies", min: 1, max: 12 },
    { key: "branching", label: "Main branches per position", min: 1, max: 3 }, { key: "totalMs", label: "Total action budget (milliseconds)", min: 200, max: 120000, step: 100 },
  ];
  return <fieldset className="prep-fields" disabled={disabled}><legend>Explicit exploration budget</legend>{fields.map(field => <label key={field.key}>{field.label}<input type="number" min={field.min} max={field.max} step={field.step ?? 1} required value={value[field.key]} onChange={event => onChange({ ...value, [field.key]: Number(event.target.value) })} /></label>)}
    <label className="checkbox-label"><input type="checkbox" checked={!!value.prefetch} onChange={event => onChange({ ...value, prefetch: event.target.checked ? 1 : 0 })} />After a practice move, prefetch at most one engine reply (within the same action budget)</label>
  </fieldset>;
}
export function AnnotationEditor({ chapter, comment, nags, shapes, disabled, onComment, onNag, onShapes, onTitle, onRepertoire, onAdopt, canAdopt }: {
  chapter: Chapter; comment: string; nags: number[]; shapes: PrepShape[]; disabled: boolean;
  onComment(text: string): void; onNag(nag: number): void; onShapes(shapes: PrepShape[]): void; onTitle(title: string): void; onRepertoire(side: Color | null): void; onAdopt(): void; canAdopt: boolean;
}) {
  const [from, setFrom] = useState("e2"), [to, setTo] = useState("e4"), [brush, setBrush] = useState<PrepShape["brush"]>("green");
  return <fieldset disabled={disabled}><legend>Chapter and selected-position annotations</legend>
    <label>Chapter title<input value={chapter.title} maxLength={180} required onChange={event => onTitle(event.target.value)} /></label>
    <label>Repertoire colour<select value={chapter.repertoire ?? ""} onChange={event => onRepertoire((event.target.value || null) as Color | null)}><option value="">Study only</option><option value="w">My White repertoire</option><option value="b">My Black repertoire</option></select></label>
    <button disabled={!canAdopt || !chapter.repertoire} onClick={onAdopt}>Adopt selected line into repertoire</button><p>New practice and engine branches are saved separately until you adopt them.</p>
    <label>Position comment<textarea maxLength={4000} rows={3} value={comment} onChange={event => onComment(event.target.value)} /></label>
    <div className="button-row" role="group" aria-label="Move quality glyphs">{MOVE_NAGS.map(nag => <button key={nag} disabled={!canAdopt} aria-label={NAG_NAMES[nag]} aria-pressed={nags.includes(nag)} onClick={() => onNag(nag)}>{nagGlyph(nag)}</button>)}</div>
    <p>Right-drag an arrow or right-click a circle. Keyboard alternative:</p>
    <div className="prep-shape-fields"><label>Shape origin<input value={from} maxLength={2} pattern="[a-h][1-8]" onChange={e => setFrom(e.target.value)} /></label><label>Shape destination (same = circle)<input value={to} maxLength={2} pattern="[a-h][1-8]" onChange={e => setTo(e.target.value)} /></label><label>Shape colour<select value={brush} onChange={e => setBrush(e.target.value as PrepShape["brush"])}>{["green", "red", "blue", "yellow"].map(color => <option key={color}>{color}</option>)}</select></label></div>
    <div className="button-row"><button disabled={!/^[a-h][1-8]$/.test(from) || !/^[a-h][1-8]$/.test(to) || shapes.length >= 64} onClick={() => onShapes([...shapes, { from: from as PrepShape["from"], to: to as PrepShape["to"], brush }])}>Add board shape</button><button disabled={!shapes.length} onClick={() => onShapes([])}>Clear position shapes</button></div>
  </fieldset>;
}
export function MemoryPosition({ item, orientation, disabled, onOpen, onAssess, onReview }: { item: PrepMemory; orientation: Color; disabled: boolean; onOpen(): void; onAssess(): void; onReview(): void }) {
  const move = item.observation;
  const refs = useMemo<MoveRef[]>(() => move.san ? [{ id: `saved-${move.id}`, san: move.san, start: 0, end: move.san.length, fenBefore: move.fen, line: [move.move], lineSan: [move.san], role: "played" }] : [], [move]);
  return <article className="prep-memory-position"><div className="button-row"><button onClick={onOpen}>Open problem position</button><span>{item.errorCount} errors / {item.seenCount} seen · {item.trend}</span></div>
    <p>{move.source === "game" ? "Imported game" : "Practice"} · {move.classification ?? "engine verdict pending"}{move.depth ? ` · depth ${move.depth}` : ""}{item.recentLoss !== null ? ` · loss ${item.recentLoss.toFixed(1)} expected-score points` : ""}</p>
    {move.san && <PrepNarration text={move.san} moveRefs={refs} orientation={orientation} />}<p>{item.flags.join(" · ")}</p>
    <div className="button-row"><button disabled={disabled || move.classification !== null} onClick={onAssess}>Assess pending move</button><button disabled={disabled || !move.bestMove || move.classification === null} onClick={onReview}>Add to spaced review</button></div>
  </article>;
}
