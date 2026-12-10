import { useReviewStore } from "../state/review";
import { useState } from "react";
import { useStore } from "../state/store";

export function isPgnInput(input: string): boolean {
  return /^\s*(?:\[|\d+\.(?:\.\.)?\s*[a-zA-Z0-9]|[KQRBN]?[a-h][1-8](?:\s|$))/.test(input);
}

export function FenInput() {
  const [input, setInput] = useState("");
  const [copied, setCopied] = useState(false);
  const [copyError, setCopyError] = useState(false);
  const { view, loading, importError, warnings, setFromInput } = useStore();
  return <section className="panel">
    <span className="eyebrow">Start anywhere</span>
    <h2>Import a position</h2>
    <p className="muted">Paste a FEN, piece placement, or Lichess analysis link.</p>
    <form onSubmit={e => { e.preventDefault(); setCopied(false); if (isPgnInput(input)) useReviewStore.getState().openPgn(input); else void setFromInput(input); }}>
      <label htmlFor="fen-input">FEN or analysis URL</label>
      <textarea aria-keyshortcuts="/" id="fen-input" value={input} onChange={e => setInput(e.target.value)} rows={3} placeholder="Paste a FEN, or type startpos" aria-invalid={!!importError} aria-describedby={importError ? "fen-error" : undefined}
        onPaste={e => { const text = e.clipboardData.getData("text"); if (isPgnInput(text)) { e.preventDefault(); useReviewStore.getState().openPgn(text); } }}
        onKeyDown={e => { if (e.key === "Enter" && !e.shiftKey) { e.preventDefault(); e.currentTarget.form?.requestSubmit(); } }} />
      <div className="button-row"><button className="primary" disabled={loading}>Load position</button>
        <select aria-label="Demo position" defaultValue="" disabled={loading} onChange={e => { if (e.target.value) { setInput(e.target.value); void setFromInput(e.target.value); } e.target.value = ""; }}>
          <option value="" disabled>Try a position…</option>
          <option value="startpos">Starting position</option>
          <option value="r3k2r/8/8/8/8/8/8/R3K2R w KQkq - 0 1">Castling</option>
          <option value="4k3/8/8/3pP3/8/8/8/4K3 w - d6 0 1">En passant</option>
          <option value="4k3/P7/8/8/8/8/8/4K3 w - - 0 1">Promotion</option>
        </select></div>
    </form>
    {importError && <p className="error" id="fen-error" role="alert">{importError}</p>}
    {warnings.length > 0 && <ul className="warnings" aria-label="FEN repairs">{warnings.map((warning, index) => <li key={index}>{warning.message}</li>)}</ul>}
    {view && <details><summary>Canonical FEN</summary><code className="fen-value">{view.fen}</code>
      <button className="small" onClick={async () => { try { await navigator.clipboard.writeText(view.fen); setCopied(true); setCopyError(false); } catch { setCopyError(true); } }}>{copied ? "Copied" : "Copy FEN"}</button>
      {copyError && <p className="error">Copy unavailable. Select the FEN above to copy it.</p>}
    </details>}
  </section>;
}
