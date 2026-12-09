import { SocraticPage } from "./pages/SocraticPage";
import { TrainPage } from "./pages/TrainPage";
import { ImportDialog } from "./components/ImportDialog";
import { ReviewPage } from "./pages/ReviewPage";
import { useReviewStore } from "./state/review";

import type { Claim } from "../shared/types";
import { NarrationPanel } from "./components/NarrationPanel";
import { EvidenceDrawer } from "./components/EvidenceDrawer";
import { useEffect, useState } from "react";
import { EvalBar } from "./components/EvalBar";
import { PvLines } from "./components/PvLines";
import { Board } from "./components/board/Board";
import { FenInput } from "./components/FenInput";
import { useStore } from "./state/store";

function AnalyzeWorkspace() {
  const state = useStore();
  const [highlight, setHighlight] = useState<Claim | null>(null);
  const [moveText, setMoveText] = useState("");
  const [moveError, setMoveError] = useState("");
  const view = state.preview?.view ?? state.view;
  const preview = state.preview;
  useEffect(() => {
    void useStore.getState().reset(); void useStore.getState().refreshHealth();
    return () => useStore.getState().closeEvidence();
  }, []);
  useEffect(() => {
    useStore.getState().startAnalysis();
    return () => useStore.getState().stopAnalysis();
  }, [state.view]);
  useEffect(() => {
    const key = (event: KeyboardEvent) => {
      if (event.target instanceof HTMLElement && (event.target.matches("input, textarea, select") || event.target.isContentEditable)) return;
      const current = useStore.getState();
      if (event.key === "Escape") { current.exitPreview(); current.stopAnalysis(); current.closeEvidence(); }
      if (current.preview && (event.key === "ArrowLeft" || event.key === "ArrowRight")) {
        event.preventDefault(); void current.stepPreview(event.key === "ArrowLeft" ? -1 : 1);
      }
    };
    window.addEventListener("keydown", key); return () => window.removeEventListener("keydown", key);
  }, []);
  const status = !view ? "Loading position…" : view.status.checkmate ? "Checkmate" : view.status.stalemate ? "Stalemate" : view.status.insufficientMaterial ? "Insufficient material" : `${view.turn === "w" ? "White" : "Black"} to move${view.status.check ? " · Check" : ""}`;
  const last = preview ? preview.view?.lastMove : state.history[state.cursor - 1];
  return <main>
    <header className="app-header"><a className="brand" href="#/analyze"><span className="brand-mark">♞</span><span>Talking Stockfish<small>LOCAL CHESS WORKSPACE</small></span></a><a href="#/train">Train</a><button onClick={() => useReviewStore.getState().openImport()}>Import game</button></header>
    <div className="intro"><span className="eyebrow">The board is yours</span><h1>Explore a position.</h1><p>Play a move, import a position, and explore the engine’s ideas.</p></div>
    {state.health && !state.health.ok && <div className="offline" role="status"><span className="status-dot" />Stockfish offline. The board and FEN import are ready to use.<details><summary>Engine details</summary><p>{state.health.engine.error ?? "Run bun run doctor to check local services."}</p></details></div>}
    <div className="workspace">
      <section className="board-column" aria-label="Position">
        <div className="board-heading"><h2 aria-live="polite">{status}</h2><span className="muted">{view ? `Move ${view.moveNumber}` : ""}</span></div>
        <div className="board-evaluation">
        <EvalBar score={state.analysis.score} orientation={state.orientation} loading={state.analysis.status === "loading"} />
        {view ? <Board board={view.board} orientation={state.orientation} legalMoves={view.legalMoves} turn={view.turn}
          {...(last ? { lastMove: last } : {})}
          {...(view.status.check ? { check: view.pieces.find(p => p.type === "k" && p.color === view.turn)!.sq } : {})}
          highlights={!preview ? highlight?.squares ?? [] : []}
          arrows={!preview && highlight ? highlight.arrows : !preview && state.hover ? [{ from: state.hover.move.from, to: state.hover.move.to }] : []}
          interactive={!state.loading && !preview} onMove={uci => { setMoveError(""); void state.playMove(uci); }} /> : <div className="board-loading">Loading board…</div>}
        </div>
        {preview && <div className="preview-controls" role="region" aria-label="PV preview">
          <span aria-live="polite">PV preview · ply {preview.ply} / {preview.line.pvUci.length}{preview.loading ? " · Loading…" : ""}</span>
          <div className="button-row"><button disabled={preview.ply === 0} onClick={() => void state.stepPreview(-1)} aria-label="Previous PV move">←</button><button disabled={preview.ply === preview.line.pvUci.length} onClick={() => void state.stepPreview(1)} aria-label="Next PV move">→</button><button onClick={state.exitPreview}>Exit preview (Esc)</button></div>
          {preview.error && <p className="error" role="alert">{preview.error}</p>}
        </div>}
        <div className="board-toolbar"><div className="button-row"><button onClick={() => void state.goTo(0)} disabled={state.loading || state.cursor === 0} aria-label="Go to start">⇤</button><button onClick={() => void state.goTo(state.cursor - 1)} disabled={state.loading || state.cursor === 0} aria-label="Previous move">←</button><button onClick={() => void state.goTo(state.cursor + 1)} disabled={state.loading || state.cursor === state.history.length} aria-label="Next move">→</button><button onClick={() => void state.goTo(state.history.length)} disabled={state.loading || state.cursor === state.history.length} aria-label="Go to end">⇥</button></div>
          <div className="button-row"><button onClick={state.flip}>Flip board</button><button disabled={state.loading} onClick={() => void state.reset()}>Reset</button></div>
        </div>
        <p className="board-hint">Click a piece, then a highlighted square. Or drag a piece.<br />Keyboard: arrow keys move focus; Enter selects a square.</p>
        <p className="sr-only" aria-live="polite">{last ? `${last.san} played. ${status}` : status}</p>
        {view?.status.fiftyMove && <p className="notice">Fifty-move rule: the halfmove clock is at least 100.</p>}
        {state.error && <div className="error" role="alert">{state.error} <button onClick={() => void state.goTo(state.cursor)}>Retry position</button></div>}
      </section>
      <aside>
        <a className="button" href={`#/socratic?fen=${encodeURIComponent(state.view?.fen ?? state.initialFen)}`}>Guess from this position</a>
        <FenInput />
        <section className="panel" aria-label="Engine analysis">
          <div className="panel-heading"><h2>Engine lines</h2><span className="count" aria-live="polite">Depth {state.analysis.depth}{state.analysis.status === "loading" ? " · searching" : ""}</span></div>
          <PvLines lines={state.analysis.lines} loading={state.analysis.status === "loading"} disabled={state.loading} onHover={state.setHover}
            onPreview={line => void state.enterPreview(line)} onPlay={uci => void state.playMove(uci)} />
          {state.analysis.terminal && <p role="status">{state.analysis.terminal === "checkmate" ? "Checkmate" : "Stalemate"} · no engine search needed.</p>}
          {state.analysis.error && <p className="error" role="alert">{state.analysis.error} <button onClick={state.startAnalysis}>Retry analysis</button></p>}
          <div className="analysis-footer"><span>{state.analysis.nps ? `${state.analysis.nps.toLocaleString()} nodes/s` : "Evaluations for White"}</span><button className="small" onClick={state.analysis.status === "loading" ? state.stopAnalysis : state.startAnalysis}>{state.analysis.status === "loading" ? "Stop analysis" : "Analyze"}</button></div>
        </section>
        <NarrationPanel played={state.cursor > 0 ? { fen: state.cursor === 1 ? state.initialFen : state.history[state.cursor - 2]!.fen, move: state.history[state.cursor - 1]!.uci } : undefined}
          fen={state.view?.fen} disabled={state.loading || !!preview} onHighlight={setHighlight} />
        <EvidenceDrawer state={state.evidence} disabled={!state.view || state.loading || !!preview} onOpen={() => void state.showEvidence()} onClose={state.closeEvidence} />
        <section className="panel">
          <div className="panel-heading"><div><span className="eyebrow">On the board</span><h2>Moves</h2></div><span className="count">{state.view?.legalMoves.length ?? 0} legal</span></div>
          <form className="move-form" onSubmit={e => {
            e.preventDefault();
            const move = state.view?.legalMoves.find(m => m.uci === moveText.trim() || m.san === moveText.trim());
            if (!move) { setMoveError("Choose a legal SAN or UCI move from this position."); return; }
            setMoveError(""); setMoveText(""); void state.playMove(move.uci);
          }}>
            <label htmlFor="move-input">Play SAN or UCI</label><div className="button-row"><input id="move-input" disabled={!!preview || state.loading} value={moveText} onChange={e => setMoveText(e.target.value)} placeholder="e4 or e2e4" autoComplete="off" /><button disabled={state.loading || !view || !!preview} className="primary">Play</button></div>
          </form>
          {moveError && <p role="alert" className="error">{moveError}</p>}
          {state.history.length ? <ol className="move-history" aria-label="Move history by ply">{state.history.map((move, index) => <li key={index}><button className={state.cursor === index + 1 ? "current" : ""} aria-current={state.cursor === index + 1 ? "step" : undefined} onClick={() => void state.goTo(index + 1)} disabled={state.loading}><span>Ply {index + 1}</span> {move.san}</button></li>)}</ol> : <p className="empty-state">Your moves will appear here.</p>}
          <div className="material"><span>Material</span><span>White <strong>{view?.material.white ?? "—"}</strong></span><span>Black <strong>{view?.material.black ?? "—"}</strong></span></div>
        </section>
        <p className="local-note">Positions stay on this machine. Engine lines are computed locally.</p>
      </aside>
    </div>
  </main>;
}

export function App() {
  const [hash, setHash] = useState(() => window.location.hash);
  useEffect(() => { const update = () => setHash(window.location.hash); window.addEventListener("hashchange", update); return () => window.removeEventListener("hashchange", update); }, []);
  const review = /^#\/review\/([^/]+)$/.exec(hash);
  return <>{hash.startsWith("#/socratic") ? <SocraticPage key={hash} query={hash.split("?")[1] ?? ""} /> : hash === "#/train" ? <TrainPage /> : review ? <ReviewPage key={review[1]} id={decodeURIComponent(review[1]!)} /> : <AnalyzeWorkspace />}<ImportDialog /></>;
}
