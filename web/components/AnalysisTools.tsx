import { useEffect, useState } from "react";
import { isMainline, MOVE_NAGS, NAG_NAMES, nagGlyph, nodeAt } from "../state/tree";
import { useStore } from "../state/store";
import "./AnalysisTools.css";

async function copy(text: string): Promise<boolean> {
  try { await navigator.clipboard.writeText(text); return true; } catch { return false; }
}
function download(text: string, name: string) {
  const url = URL.createObjectURL(new Blob([text], { type: "application/x-chess-pgn" }));
  const link = Object.assign(document.createElement("a"), { href: url, download: name });
  document.body.append(link); link.click(); link.remove(); URL.revokeObjectURL(url);
}

/** Opening name (only when a local openings.tsv exists); renders nothing otherwise. */
export function OpeningName() {
  const opening = useStore(s => s.opening);
  return opening ? <p className="opening-name" aria-live="polite"><span className="muted">{opening.eco}</span> {opening.name}</p> : null;
}

/** Annotate the current move: one quality NAG (!, ?, !!, ??, !?, ?!), a comment, and side-line actions. */
export function MoveAnnotations() {
  const { tree, line, cursor, loading } = useStore();
  const path = line.slice(0, cursor), node = cursor ? nodeAt(tree, path) : null;
  const [draft, setDraft] = useState(node?.comment ?? "");
  useEffect(() => setDraft(node?.comment ?? ""), [node?.id, node?.comment]);
  if (!node) return <p className="empty-state">Select a move to annotate it.</p>;
  const save = () => { if ((node.comment ?? "") !== draft.trim()) useStore.getState().setComment(path, draft); };
  const side = !isMainline(tree, path);
  return <section className="move-annotations" aria-label={`Annotate ${node.san}`}>
    <div className="button-row nag-row" role="group" aria-label="Move quality">{MOVE_NAGS.map(nag => <button key={nag} type="button" className="small" aria-pressed={!!node.nags?.includes(nag)} title={NAG_NAMES[nag]}
      aria-label={NAG_NAMES[nag]} onClick={() => useStore.getState().toggleNag(path, nag)}>{nagGlyph(nag)}</button>)}</div>
    <label htmlFor="move-comment">Comment on {node.san}</label>
    <textarea id="move-comment" rows={2} maxLength={4000} value={draft} onChange={e => setDraft(e.target.value)} onBlur={save}
      onKeyDown={e => { if (e.key === "Enter" && !e.shiftKey) { e.preventDefault(); save(); } }} placeholder="Add a comment (Enter saves)" />
    <div className="button-row">
      {side && <button type="button" className="small" disabled={loading} onClick={() => useStore.getState().promoteVariation(path)}>Promote variation</button>}
      <button type="button" className="small" disabled={loading} onClick={() => void useStore.getState().deleteVariation(path)}>Delete from here</button>
    </div>
  </section>;
}

/** Copy/download the analysis as PGN (side lines, comments and NAGs), copy FEN, or load a PGN into the tree. */
export function PgnTools() {
  const loading = useStore(s => s.loading);
  const [text, setText] = useState(""), [message, setMessage] = useState(""), [error, setError] = useState("");
  const say = (ok: boolean, done: string) => setMessage(ok ? done : "Copy failed: your browser blocked clipboard access.");
  return <section className="pgn-tools" aria-label="PGN and FEN">
    <div className="button-row">
      <button type="button" className="small" onClick={async () => say(await copy(useStore.getState().exportPgn()), "PGN copied.")}>Copy PGN</button>
      <button type="button" className="small" onClick={() => { download(useStore.getState().exportPgn(), "analysis.pgn"); setMessage("PGN downloaded."); }}>Download PGN</button>
      <button type="button" className="small" onClick={async () => say(await copy(useStore.getState().view?.fen ?? ""), "FEN copied.")}>Copy FEN</button>
    </div>
    <label htmlFor="pgn-tree-input">Load PGN into analysis</label>
    <textarea id="pgn-tree-input" rows={3} value={text} onChange={e => setText(e.target.value)} placeholder="1. e4 e5 (1... c5 2. Nf3) 2. Nf3 {A comment} Nc6 $1 *" />
    <button type="button" className="small" disabled={loading || !text.trim()} onClick={async () => {
      setMessage(""); const failure = await useStore.getState().loadPgn(text); setError(failure ?? "");
      if (!failure) { setText(""); setMessage("PGN loaded with its side lines and comments."); }
    }}>Load PGN</button>
    {error && <p className="error" role="alert">{error}</p>}
    {message && <p role="status">{message}</p>}
  </section>;
}

export function AnalysisTools() {
  return <div className="analysis-tools"><OpeningName /><MoveAnnotations /><PgnTools /></div>;
}
