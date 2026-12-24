import { Icon } from "./Icon";
import { useEffect, useRef, useState } from "react";
import type { GameSummary } from "../../shared/types";
import { ApiFailure } from "../api/client";
import { reviewApi } from "../api/review";
import { getEnginePrefs } from "../state/enginePrefs";
import { useReviewStore } from "../state/review";
export function ImportDialog() {
  const draft = useReviewStore(s => s.pgnDraft), open = useReviewStore(s => s.importOpen), close = useReviewStore(s => s.closeImport);
  const [tab, setTab] = useState<"pgn" | "lichess" | "chesscom">("pgn"), [pgn, setPgn] = useState(""), [username, setUsername] = useState(""), [max, setMax] = useState(10), [side, setSide] = useState(""), [month, setMonth] = useState(new Date().toISOString().slice(0, 7));
  const [games, setGames] = useState<GameSummary[]>([]), [picked, setPicked] = useState(""), [busy, setBusy] = useState(false), [error, setError] = useState("");
  const dialog = useRef<HTMLDialogElement>(null), request = useRef<AbortController>();
  useEffect(() => { if (open) { if (draft !== null) { setPgn(draft); setTab("pgn"); } dialog.current?.showModal(); setError(""); setBusy(false); const controller = new AbortController(); request.current = controller; void reviewApi.games(controller.signal).then(games => { if (!controller.signal.aborted) setGames(games); }).catch(() => {}); } else { dialog.current?.close(); request.current?.abort(); } return () => request.current?.abort(); }, [open, draft]);
  async function readFile(file?: File) {
    if (!file) return;
    if (file.size > 1024 * 1024) { setError("PGN exceeds 1 MB"); return; }
    setPgn(await file.text()); setTab("pgn");
  }
  return <dialog ref={dialog} className="import-dialog" onCancel={close} onClose={close} aria-labelledby="import-title"><div className="panel-heading"><h2 id="import-title">Import a game</h2><button type="button" onClick={close} aria-label="Close import dialog"><Icon name="close" /></button></div>
    <div className="button-row" role="tablist" aria-label="Import source" onKeyDown={event => {
      const names = ["pgn", "lichess", "chesscom"] as const, index = names.indexOf(tab);
      const next = event.key === "ArrowRight" ? (index + 1) % 3 : event.key === "ArrowLeft" ? (index + 2) % 3 : event.key === "Home" ? 0 : event.key === "End" ? 2 : -1;
      if (next >= 0) { event.preventDefault(); const name = names[next]!; setTab(name); document.getElementById(`import-tab-${name}`)?.focus(); }
    }}>{(["pgn", "lichess", "chesscom"] as const).map(name => <button key={name} id={`import-tab-${name}`} role="tab" aria-controls="import-tab-panel" tabIndex={tab === name ? 0 : -1} aria-selected={tab === name} onClick={() => { setTab(name); setError(""); }}>{name === "pgn" ? "PGN" : name === "lichess" ? "Lichess" : "chess.com"}</button>)}</div>
    <form role="tabpanel" id="import-tab-panel" aria-labelledby={`import-tab-${tab}`} onSubmit={async e => {
      e.preventDefault(); request.current?.abort(); const controller = new AbortController(); request.current = controller; setBusy(true); setError("");
      try {
        const color = side === "w" || side === "b" ? side : undefined;
        const imported = tab === "pgn" ? await reviewApi.importPgn(pgn, color, controller.signal) : tab === "lichess" ? await reviewApi.importLichess({ ...(username.startsWith("https://") ? { game: username } : { username, max }), ...(color ? { side: color } : {}) }, controller.signal) : await reviewApi.importChesscom({ username, year: Number(month.slice(0, 4)), month: Number(month.slice(5)), ...(color ? { side: color } : {}) }, controller.signal);
        if (!controller.signal.aborted) { setGames(imported); setPicked(imported[0]?.id ?? ""); }
      } catch (cause) { if (!controller.signal.aborted) setError(`${cause instanceof Error ? cause.message : String(cause)}${cause instanceof ApiFailure && cause.details.retryAfter ? ` · Retry after ${cause.details.retryAfter}s` : ""}`); }
      finally { if (request.current === controller) setBusy(false); }
    }}>
      {tab === "pgn" ? <div onDragOver={e => e.preventDefault()} onDrop={e => { e.preventDefault(); void readFile(e.dataTransfer.files[0]); }}><label htmlFor="pgn-text">Paste PGN or drop a file</label><textarea id="pgn-text" rows={7} value={pgn} onChange={e => setPgn(e.target.value)} required /><label htmlFor="pgn-file">PGN file (up to 1 MB)</label><input id="pgn-file" type="file" accept=".pgn,text/plain" onChange={e => void readFile(e.target.files?.[0])} /></div> : <><label htmlFor="import-user">{tab === "lichess" ? "Public username or game URL" : "Public username"}</label><input id="import-user" value={username} onChange={e => setUsername(e.target.value)} required />{tab === "lichess" ? <><label htmlFor="import-max">Max games</label><input id="import-max" type="number" min={1} max={50} value={max} onChange={e => setMax(Number(e.target.value))} /></> : <><label htmlFor="import-month">Month</label><input id="import-month" type="month" value={month} onChange={e => setMonth(e.target.value)} required /><p className="muted">Independent app; not affiliated with chess.com. Archives over 50 games must be split as PGN.</p></>}</>}
      <label htmlFor="import-side">Learner’s side</label><select id="import-side" value={side} onChange={e => setSide(e.target.value)}><option value="">{tab === "pgn" ? "Both sides" : "Detect from username"}</option><option value="w">White</option><option value="b">Black</option></select><button className="primary" disabled={busy}>{busy ? "Importing…" : "Import games"}</button>
    </form>
    {error && <p role="alert" className="error">{error}</p>}
    <fieldset disabled={busy}><legend>Choose a game</legend>{!games.length && <p>No imported games yet.</p>}{games.map(game => <label key={game.id} className="import-game"><input type="radio" name="game" value={game.id} checked={picked === game.id} onChange={() => setPicked(game.id)} /><span>{game.white} · {game.black} · {game.result} · {game.plyCount} plies{game.warnings.map((warning, i) => <small key={i}>{warning}</small>)}</span></label>)}</fieldset>
    <button className="primary" disabled={!picked || busy} onClick={async () => {
      setBusy(true); setError(""); const controller = new AbortController(); request.current = controller;
      try { const result = await reviewApi.start({ gameId: picked, depth: getEnginePrefs().reviewDepth, multipv: getEnginePrefs().multipv }, controller.signal); if (!controller.signal.aborted) { close(); window.location.hash = `/review/${result.reviewId}`; } }
      catch (cause) { if (!controller.signal.aborted) setError(String(cause)); }
      finally { setBusy(false); }
    }}>Review selected game</button>
  </dialog>;
}
