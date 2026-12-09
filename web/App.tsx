import { useEffect, useState } from "react";
import { Board } from "./components/board/Board";
import { FenInput } from "./components/FenInput";
import { useStore } from "./state/store";

export function App() {
  const state = useStore();
  const [moveText, setMoveText] = useState("");
  const [moveError, setMoveError] = useState("");
  const { view } = state;
  useEffect(() => { void useStore.getState().reset(); void useStore.getState().refreshHealth(); }, []);
  const status = !view ? "Loading position…" : view.status.checkmate ? "Checkmate" : view.status.stalemate ? "Stalemate" : view.status.insufficientMaterial ? "Insufficient material" : `${view.turn === "w" ? "White" : "Black"} to move${view.status.check ? " · Check" : ""}`;
  const last = state.history[state.cursor - 1];
  return <main>
    <header className="app-header"><a className="brand" href="#/analyze"><span className="brand-mark">♞</span><span>Talking Stockfish<small>LOCAL CHESS WORKSPACE</small></span></a><span className="milestone">Chess core · M1</span></header>
    <div className="intro"><span className="eyebrow">The board is yours</span><h1>Explore a position.</h1><p>Play a move, import a position, and see what’s legal.</p></div>
    {state.health && !state.health.ok && <div className="offline" role="status"><span className="status-dot" />Stockfish offline. The board and FEN import are ready to use.<details><summary>Engine details</summary><p>{state.health.engine.error ?? "Run bun run doctor to check local services."}</p></details></div>}
    <div className="workspace">
      <section className="board-column" aria-label="Position">
        <div className="board-heading"><h2 aria-live="polite">{status}</h2><span className="muted">{view ? `Move ${view.moveNumber}` : ""}</span></div>
        {view ? <Board board={view.board} orientation={state.orientation} legalMoves={view.legalMoves} turn={view.turn}
          {...(last ? { lastMove: last } : {})}
          {...(view.status.check ? { check: view.pieces.find(p => p.type === "k" && p.color === view.turn)!.sq } : {})}
          interactive={!state.loading} onMove={uci => { setMoveError(""); void state.playMove(uci); }} /> : <div className="board-loading">Loading board…</div>}
        <div className="board-toolbar"><div className="button-row"><button onClick={() => void state.goTo(0)} disabled={state.loading || state.cursor === 0} aria-label="Go to start">⇤</button><button onClick={() => void state.goTo(state.cursor - 1)} disabled={state.loading || state.cursor === 0} aria-label="Previous move">←</button><button onClick={() => void state.goTo(state.cursor + 1)} disabled={state.loading || state.cursor === state.history.length} aria-label="Next move">→</button><button onClick={() => void state.goTo(state.history.length)} disabled={state.loading || state.cursor === state.history.length} aria-label="Go to end">⇥</button></div>
          <div className="button-row"><button onClick={state.flip}>Flip board</button><button disabled={state.loading} onClick={() => void state.reset()}>Reset</button></div>
        </div>
        <p className="board-hint">Click a piece, then a highlighted square. Or drag a piece.<br />Keyboard: arrow keys move focus; Enter selects a square.</p>
        <p className="sr-only" aria-live="polite">{last ? `${last.san} played. ${status}` : status}</p>
        {view?.status.fiftyMove && <p className="notice">Fifty-move rule: the halfmove clock is at least 100.</p>}
        {state.error && <div className="error" role="alert">{state.error} <button onClick={() => void state.goTo(state.cursor)}>Retry position</button></div>}
      </section>
      <aside>
        <FenInput />
        <section className="panel">
          <div className="panel-heading"><div><span className="eyebrow">On the board</span><h2>Moves</h2></div><span className="count">{view?.legalMoves.length ?? 0} legal</span></div>
          <form className="move-form" onSubmit={e => {
            e.preventDefault();
            const move = view?.legalMoves.find(m => m.uci === moveText.trim() || m.san === moveText.trim());
            if (!move) { setMoveError("Choose a legal SAN or UCI move from this position."); return; }
            setMoveError(""); setMoveText(""); void state.playMove(move.uci);
          }}>
            <label htmlFor="move-input">Play SAN or UCI</label><div className="button-row"><input id="move-input" value={moveText} onChange={e => setMoveText(e.target.value)} placeholder="e4 or e2e4" autoComplete="off" /><button disabled={state.loading || !view} className="primary">Play</button></div>
          </form>
          {moveError && <p role="alert" className="error">{moveError}</p>}
          {state.history.length ? <ol className="move-history" aria-label="Move history by ply">{state.history.map((move, index) => <li key={index}><button className={state.cursor === index + 1 ? "current" : ""} aria-current={state.cursor === index + 1 ? "step" : undefined} onClick={() => void state.goTo(index + 1)} disabled={state.loading}><span>Ply {index + 1}</span> {move.san}</button></li>)}</ol> : <p className="empty-state">Your moves will appear here.</p>}
          <div className="material"><span>Material</span><span>White <strong>{view?.material.white ?? "—"}</strong></span><span>Black <strong>{view?.material.black ?? "—"}</strong></span></div>
        </section>
        <p className="local-note">Positions stay on this machine. Engine analysis arrives in M2.</p>
      </aside>
    </div>
  </main>;
}
