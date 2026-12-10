import { useCurrentMove } from "./hooks/currentMove";
import { AppHeader } from "./components/AppHeader";
import { SettingsPage } from "./pages/SettingsPage";
import { StatusBar } from "./components/StatusBar";
import { boardOrientation, useSettingsStore } from "./state/settings";
import { toggleBestMoveArrow, useShortcuts } from "./hooks/shortcuts";
import { ThreatToggle, useThreat } from "./components/ThreatToggle";
import { SocraticPage } from "./pages/SocraticPage";

import { HumanVsEngine } from "./components/HumanVsEngine";
import { TrainPage } from "./pages/TrainPage";
import { ImportDialog } from "./components/ImportDialog";
import { ReviewPage } from "./pages/ReviewPage";
import { useReviewStore } from "./state/review";

import type { Claim, Square } from "../shared/types";
import { NarrationPanel } from "./components/NarrationPanel";
import { EvidenceDrawer } from "./components/EvidenceDrawer";
import { useEffect, useRef, useState } from "react";
import { EvalBar } from "./components/EvalBar";
import { PvLines } from "./components/PvLines";
import { Board } from "./components/board/Board";
import { FenInput } from "./components/FenInput";
import { AnalysisTools } from "./components/AnalysisTools";
import { useStore } from "./state/store";

const ANALYZE_TABS = [["moves", "Engine & moves"], ["explain", "Explain"], ["tools", "Position tools"]] as const;
type AnalyzeTab = typeof ANALYZE_TABS[number][0];

function AnalyzeWorkspace() {
  const state = useStore(), settings = useSettingsStore(s => s.settings);
  const [flipped, setFlipped] = useState(false);
  const [threats, setThreats] = useState(settings.showThreats);
  useEffect(() => setThreats(settings.showThreats), [settings.showThreats]);
  const [highlight, setHighlight] = useState<Claim | null>(null);
  const [moveText, setMoveText] = useState("");
  const [moveError, setMoveError] = useState("");
  // One side panel is visible at a time so the board and move list fit the viewport without page scrolling.
  const [sideTab, setSideTab] = useState<AnalyzeTab>("moves");
  const focusFen = useRef(false);
  useEffect(() => { const reveal = () => { focusFen.current = true; setSideTab("tools"); }; window.addEventListener("talking-stockfish:focus-fen", reveal); return () => window.removeEventListener("talking-stockfish:focus-fen", reveal); }, []);
  useEffect(() => { if (sideTab === "tools" && focusFen.current) { focusFen.current = false; document.getElementById("fen-input")?.focus(); } }, [sideTab]);
  const view = state.preview?.view ?? state.view;
  const preview = state.preview;
  useEffect(() => {
    void useStore.getState().reset(); void useStore.getState().refreshHealth();
    return () => useStore.getState().closeEvidence();
  }, []);
  useEffect(() => {
    if (state.analysisEnabled) useStore.getState().startAnalysis();
    return () => useStore.getState().stopAnalysis();
  }, [state.view, state.analysisEnabled, settings.depth, settings.multipv]);
  useEffect(() => { if (state.view) useStore.setState({ orientation: boardOrientation(settings.orientation, state.view.turn, flipped) }); }, [state.view?.turn, settings.orientation, flipped]);
  const threat = useThreat(state.view?.fen, threats && !preview);
  useShortcuts({
    previous: () => { const s = useStore.getState(); if (s.preview) void s.stepPreview(-1); else void s.goTo(s.cursor - 1); },
    next: () => { const s = useStore.getState(); if (s.preview) void s.stepPreview(1); else void s.goTo(s.cursor + 1); },
    start: () => { const s = useStore.getState(); if (s.preview) void s.enterPreview(s.preview.line, 0); else void s.goTo(0); },
    end: () => { const s = useStore.getState(); if (s.preview) void s.enterPreview(s.preview.line, s.preview.line.pvUci.length); else void s.goTo(s.history.length); },
    engine: () => useStore.getState().setAnalysisEnabled(!useStore.getState().analysisEnabled),
    threat: () => setThreats(value => !value),
    explain: () => { setSideTab("explain"); document.querySelector<HTMLButtonElement>("#analyze-explain [data-explain-action]")?.click(); },
    escape: () => { const s = useStore.getState(); s.exitPreview(); s.stopAnalysis(); s.closeEvidence(); setThreats(false); },
    arrows: toggleBestMoveArrow,
    playBest: () => { const s = useStore.getState(), uci = s.analysis.lines[0]?.pvUci[0]; if (uci && !s.preview && !s.loading) void s.playMove(uci); },
  });
  const bestUci = state.analysis.lines[0]?.pvUci[0];
  const moveScroll = useCurrentMove(state.cursor);
  const status = !view ? "Loading position…" : view.status.checkmate ? "Checkmate" : view.status.stalemate ? "Stalemate" : view.status.insufficientMaterial ? "Insufficient material" : `${view.turn === "w" ? "White" : "Black"} to move${view.status.check ? " · Check" : ""}`;
  const last = preview ? preview.view?.lastMove : state.history[state.cursor - 1];
  return <main id="main-content" className="analyze-page" tabIndex={-1}>
    <AppHeader page="analyze" />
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
          arrows={!preview ? [...(highlight?.arrows.map(arrow => ({ ...arrow, kind: "claim" as const })) ?? (state.hover ? [{ from: state.hover.move.from, to: state.hover.move.to }] : [])), ...(threats && threat.probe?.real && threat.probe.threatMove ? [{ from: threat.probe.threatMove.from, to: threat.probe.threatMove.to, kind: "threat" as const }] : [])] : []}
          bestMove={!preview && bestUci ? { from: bestUci.slice(0, 2) as Square, to: bestUci.slice(2, 4) as Square } : null}
          interactive={!state.loading && !preview} onMove={uci => { setMoveError(""); void state.playMove(uci); }} /> : <div className="board-loading">Loading board…</div>}
        </div>
        {preview && <div className="preview-controls" role="region" aria-label="PV preview">
          <span aria-live="polite">PV preview · ply {preview.ply} / {preview.line.pvUci.length}{preview.loading ? " · Loading…" : ""}</span>
          <div className="button-row"><button disabled={preview.ply === 0} onClick={() => void state.stepPreview(-1)} aria-label="Previous PV move">←</button><button disabled={preview.ply === preview.line.pvUci.length} onClick={() => void state.stepPreview(1)} aria-label="Next PV move">→</button><button onClick={state.exitPreview}>Exit preview (Esc)</button></div>
          {preview.error && <p className="error" role="alert">{preview.error}</p>}
        </div>}
        <div className="board-toolbar"><div className="button-row"><button onClick={() => void state.goTo(0)} disabled={state.loading || state.cursor === 0} aria-label="Go to start">⇤</button><button onClick={() => void state.goTo(state.cursor - 1)} disabled={state.loading || state.cursor === 0} aria-label="Previous move">←</button><button onClick={() => void state.goTo(state.cursor + 1)} disabled={state.loading || state.cursor === state.history.length} aria-label="Next move">→</button><button onClick={() => void state.goTo(state.history.length)} disabled={state.loading || state.cursor === state.history.length} aria-label="Go to end">⇥</button></div>
          <div className="button-row"><button data-flip-board aria-keyshortcuts="F" onClick={() => setFlipped(value => !value)}>Flip board</button><button disabled={state.loading} onClick={() => void state.reset()}>Reset</button></div>
        </div>
        <p className="board-hint">Click a piece, then a highlighted square. Or drag a piece.<br />Keyboard: arrow keys move focus; Enter selects a square.</p>
        <p className="sr-only" aria-live="polite">{last ? `${last.san} played. ${status}` : status}</p>
        {view?.status.fiftyMove && <p className="notice">Fifty-move rule: the halfmove clock is at least 100.</p>}
        {state.error && <div className="error" role="alert">{state.error} <button onClick={() => void state.goTo(state.cursor)}>Retry position</button></div>}
      </section>
      <aside className="analyze-side">
        <div className="button-row analyze-tabs" role="tablist" aria-label="Analysis panels">
          {ANALYZE_TABS.map(([name, label], index) => <button key={name} id={`analyze-${name}-tab`} role="tab" aria-selected={sideTab === name} aria-controls={`analyze-${name}`} tabIndex={sideTab === name ? 0 : -1} onClick={() => setSideTab(name)} onKeyDown={event => {
            const keys: Record<string, number> = { ArrowLeft: index - 1, ArrowRight: index + 1, Home: 0, End: ANALYZE_TABS.length - 1 };
            if (!(event.key in keys)) return;
            event.preventDefault(); const next = ANALYZE_TABS[(keys[event.key]! + ANALYZE_TABS.length) % ANALYZE_TABS.length]![0];
            setSideTab(next); document.getElementById(`analyze-${next}-tab`)?.focus();
          }}>{label}</button>)}
          <a className="button analyze-guess" href={`#/socratic?fen=${encodeURIComponent(state.view?.fen ?? state.initialFen)}`}>Guess from this position</a>
        </div>
        <div id="analyze-moves" role="tabpanel" aria-labelledby="analyze-moves-tab" className="analyze-panel analyze-main" hidden={sideTab !== "moves"}>
          <section className="panel" aria-label="Engine analysis">
            <div className="panel-heading"><h2>Engine lines</h2><span className="count" aria-live="polite">Depth {state.analysis.depth}{state.analysis.status === "loading" ? " · searching" : ""}</span></div>
            <PvLines lines={state.analysis.lines} loading={state.analysis.status === "loading"} disabled={state.loading} onHover={state.setHover}
              onPreview={line => void state.enterPreview(line)} onPlay={uci => void state.playMove(uci)} />
            {state.analysis.terminal && <p role="status">{state.analysis.terminal === "checkmate" ? "Checkmate" : "Stalemate"} · no engine search needed.</p>}
            {state.analysis.error && <p className="error" role="alert">{state.analysis.error} <button onClick={state.startAnalysis}>Retry analysis</button></p>}
            <div className="analysis-footer"><span>{state.analysis.nps ? `${state.analysis.nps.toLocaleString()} nodes/s` : "Evaluations for White"}</span><button className="small" aria-keyshortcuts="E" onClick={() => { if (!state.analysisEnabled) state.setAnalysisEnabled(true); else if (state.analysis.status === "loading") state.setAnalysisEnabled(false); else state.startAnalysis(); }}>{!state.analysisEnabled ? "Enable analysis" : state.analysis.status === "loading" ? "Stop analysis" : "Analyze"}</button></div>
          </section>
          <section className="panel analyze-moves" aria-label="Moves">
            <div className="panel-heading"><div><span className="eyebrow">On the board</span><h2>Moves</h2></div><span className="count">{state.view?.legalMoves.length ?? 0} legal</span></div>
            <form className="move-form" onSubmit={e => {
              e.preventDefault();
              const move = state.view?.legalMoves.find(m => m.uci === moveText.trim() || m.san === moveText.trim());
              if (!move) { setMoveError("Choose a legal SAN or UCI move from this position."); return; }
              setMoveError(""); setMoveText(""); void state.playMove(move.uci);
            }}>
              <label htmlFor="move-input">Play SAN or UCI</label><div className="button-row"><input id="move-input" aria-invalid={!!moveError} aria-describedby={moveError ? "move-error" : undefined} disabled={!!preview || state.loading} value={moveText} onChange={e => setMoveText(e.target.value)} placeholder="e4 or e2e4" autoComplete="off" /><button disabled={state.loading || !view || !!preview} className="primary">Play</button></div>
            </form>
            {moveError && <p id="move-error" role="alert" className="error">{moveError}</p>}
            {state.history.length ? <ol ref={moveScroll} tabIndex={0} className="move-history" aria-label="Move history by ply">{state.history.map((move, index) => <li key={index}><button className={state.cursor === index + 1 ? "current" : ""} aria-current={state.cursor === index + 1 ? "step" : undefined} onClick={() => void state.goTo(index + 1)} disabled={state.loading}><span>Ply {index + 1}</span> {move.san}</button></li>)}</ol> : <p className="empty-state">Your moves will appear here.</p>}
            <div className="material"><span>Material</span><span>White <strong>{view?.material.white ?? "—"}</strong></span><span>Black <strong>{view?.material.black ?? "—"}</strong></span></div>
          </section>
        </div>
        <div id="analyze-explain" role="tabpanel" aria-labelledby="analyze-explain-tab" className="analyze-panel analyze-scroll" hidden={sideTab !== "explain"}>
          <NarrationPanel played={state.cursor > 0 ? { fen: state.cursor === 1 ? state.initialFen : state.history[state.cursor - 2]!.fen, move: state.history[state.cursor - 1]!.uci } : undefined}
            fen={state.view?.fen} disabled={state.loading || !!preview} onHighlight={setHighlight} />
          <ThreatToggle enabled={threats} toggle={() => setThreats(value => !value)} {...threat} />
          <EvidenceDrawer state={state.evidence} disabled={!state.view || state.loading || !!preview} onOpen={() => void state.showEvidence()} onClose={state.closeEvidence} />
        </div>
        <div id="analyze-tools" role="tabpanel" aria-labelledby="analyze-tools-tab" className="analyze-panel analyze-scroll" hidden={sideTab !== "tools"}>
          <FenInput />
          <AnalysisTools />
          <HumanVsEngine maia={state.health?.maia} fen={state.view?.fen} lines={state.analysis.lines} disabled={state.loading || !!preview} paused={!state.analysisEnabled} />
          <p className="local-note">Positions stay on this machine. Engine lines are computed locally.</p>
        </div>
      </aside>
    </div>
  </main>;
}

export function App() {
  const focusFen = useRef(false);
  const [hash, setHash] = useState(() => window.location.hash);
  useEffect(() => { const update = () => setHash(window.location.hash); window.addEventListener("hashchange", update); return () => window.removeEventListener("hashchange", update); }, []);
  useEffect(() => { const focus = () => { const field = document.getElementById("fen-input"); if (field) field.focus(); else { focusFen.current = true; window.location.hash = "/analyze"; } }; window.addEventListener("talking-stockfish:focus-fen", focus); return () => window.removeEventListener("talking-stockfish:focus-fen", focus); }, []);
  const settings = useSettingsStore(s => s.settings);
  useEffect(() => { void useSettingsStore.getState().load(); void useStore.getState().refreshHealth(); const timer = setInterval(() => void useStore.getState().refreshHealth(), 5000); return () => clearInterval(timer); }, []);
  useEffect(() => { document.documentElement.dataset.theme = settings.theme; }, [settings.theme]);
  useEffect(() => { const title = document.querySelector<HTMLElement>("main h1"); if (title) { title.tabIndex = -1; title.id = "page-title"; title.focus(); document.title = `${title.textContent} · Talking Stockfish`; } if (focusFen.current) { document.getElementById("fen-input")?.focus(); focusFen.current = false; } }, [hash]);
  const review = /^#\/review\/([^/]+)$/.exec(hash);
  return <><a className="skip-link" href="#page-title" onClick={event => { event.preventDefault(); document.querySelector<HTMLElement>("main h1")?.focus(); }}>Skip to main content</a>{hash === "#/settings" ? <SettingsPage /> : hash.startsWith("#/socratic") ? <SocraticPage key={hash} query={hash.split("?")[1] ?? ""} /> : hash === "#/train" ? <TrainPage /> : review ? <ReviewPage key={review[1]} id={decodeURIComponent(review[1]!)} /> : <AnalyzeWorkspace />}<ImportDialog /><StatusBar /></>;
}
