import { useEffect, useState } from "react";
import type { Claim, Square } from "../../shared/types";
import { MoveAnnotations, OpeningName, PgnTools } from "../components/AnalysisTools";
import { EvalBar } from "../components/EvalBar";
import { EvidenceDrawer } from "../components/EvidenceDrawer";
import { FenInput } from "../components/FenInput";
import { BoardFrame, ControlBar, EngineHeader, PlayerStrip, type FrameTab } from "../components/frame/BoardFrame";
import { TreeMoveTable } from "../components/frame/TreeMoveTable";
import { HumanVsEngine } from "../components/HumanVsEngine";
import { NarrationPanel } from "../components/NarrationPanel";
import { LunaPanel } from "../components/LunaPanel";
import { PvLines } from "../components/PvLines";
import { MovePreviewProvider } from "../components/board/preview";
import { ThreatToggle, useThreat } from "../components/ThreatToggle";
import { Board } from "../components/board/Board";
import { ExplainBadge, explainFromBadge, lastMoveBadge } from "../components/board/ExplainBadge";
import { toggleBestMoveArrow, useShortcuts } from "../hooks/shortcuts";
import { useBoardOrientation } from "../state/orientation";
import { useReviewStore } from "../state/review";
import { useSettingsStore } from "../state/settings";
import { useStore } from "../state/store";
import { moveListModel } from "../state/tree";

export function AnalyzePage() {
  const state = useStore(), settings = useSettingsStore(s => s.settings);
  const [threats, setThreats] = useState(settings.showThreats);
  useEffect(() => setThreats(settings.showThreats), [settings.showThreats]);
  const [highlight, setHighlight] = useState<Claim | null>(null);
  const [moveText, setMoveText] = useState(""), [moveError, setMoveError] = useState("");
  const [openTab, setOpenTab] = useState<string | null>(null);
  const view = state.preview?.view ?? state.view, preview = state.preview;
  const { orientation, flip } = useBoardOrientation("analyze", { preference: settings.orientation });
  useEffect(() => { useStore.setState({ orientation }); }, [orientation]);
  useEffect(() => {
    void useStore.getState().reset(); void useStore.getState().refreshHealth();
    return () => useStore.getState().closeEvidence();
  }, []);
  useEffect(() => {
    if (state.analysisEnabled) useStore.getState().startAnalysis();
    return () => useStore.getState().stopAnalysis();
  }, [state.view, state.analysisEnabled, settings.depth, settings.multipv]);
  // "/" focuses the FEN field and "X" explains: both live in underboard tabs, so open those first.
  const [focusFen, setFocusFen] = useState(false);
  useEffect(() => { const reveal = () => { setOpenTab("fen"); setFocusFen(true); }; window.addEventListener("talking-stockfish:focus-fen", reveal); return () => window.removeEventListener("talking-stockfish:focus-fen", reveal); }, []);
  useEffect(() => { if (focusFen && openTab === "fen") { setFocusFen(false); document.getElementById("fen-input")?.focus(); } }, [focusFen, openTab]);
  const threat = useThreat(state.view?.fen, threats && !preview);
  const go = (cursor: number) => void useStore.getState().goTo(cursor);
  useShortcuts({
    previous: () => { const s = useStore.getState(); if (s.preview) void s.stepPreview(-1); else void s.step(-1); },
    next: () => { const s = useStore.getState(); if (s.preview) void s.stepPreview(1); else void s.step(1); },
    start: () => { const s = useStore.getState(); if (s.preview) void s.enterPreview(s.preview.line, 0); else go(0); },
    end: () => { const s = useStore.getState(); if (s.preview) void s.enterPreview(s.preview.line, s.preview.line.pvUci.length); else go(s.history.length); },
    engine: () => useStore.getState().setAnalysisEnabled(!useStore.getState().analysisEnabled),
    threat: () => setThreats(value => !value),
    flip,
    explain: () => { setOpenTab("explain"); document.querySelector<HTMLButtonElement>("#under-explain [data-explain-action]")?.click(); },
    escape: () => { const s = useStore.getState(); s.exitPreview(); s.stopAnalysis(); s.closeEvidence(); setThreats(false); },
    arrows: toggleBestMoveArrow,
    playBest: () => { const s = useStore.getState(), uci = s.analysis.lines[0]?.pvUci[0]; if (uci && !s.preview && !s.loading) void s.playMove(uci); },
  });
  const bestUci = state.analysis.lines[0]?.pvUci[0];
  const status = !view ? "Loading position…" : view.status.checkmate ? "Checkmate" : view.status.stalemate ? "Stalemate" : view.status.insufficientMaterial ? "Insufficient material" : `${view.turn === "w" ? "White" : "Black"} to move${view.status.check ? " · Check" : ""}`;
  const last = preview ? preview.view?.lastMove : state.history[state.cursor - 1];
  const engineToggle = () => { if (!state.analysisEnabled) state.setAnalysisEnabled(true); else if (state.analysis.status === "loading") state.setAnalysisEnabled(false); else state.startAnalysis(); };
  const strip = (color: "w" | "b") => <PlayerStrip color={color} name={color === "w" ? "White" : "Black"} toMove={view?.turn === color}
    detail={color === view?.turn ? status.replace(/^(White|Black) to move( · )?/, "") : ""} />;
  const badge = lastMoveBadge(last, !!preview || state.loading);
  const rows = moveListModel(state.tree, state.line.slice(0, state.cursor), state.initialFen);
  const previousMove = (cursor: number) => cursor > 0 ? { fenBefore: cursor === 1 ? state.initialFen : state.history[cursor - 2]!.fen, uci: state.history[cursor - 1]!.uci } : undefined;
  const tabs: FrameTab[] = [
    { id: "luna", label: "Insights", content: <LunaPanel fen={state.view?.fen} lastMove={previousMove(state.cursor)} orientation={orientation} disabled={state.loading || !!preview} /> },
    { id: "explain", label: "Explanation", content: <NarrationPanel lastMove={previousMove(state.cursor)} orientation={orientation} compact played={state.cursor > 0 ? { fen: state.cursor === 1 ? state.initialFen : state.history[state.cursor - 2]!.fen, move: state.history[state.cursor - 1]!.uci, ...(previousMove(state.cursor - 1) ? { lastMove: previousMove(state.cursor - 1)! } : {}) } : undefined} fen={state.view?.fen} disabled={state.loading || !!preview} onHighlight={setHighlight} /> },
    { id: "evidence", label: "Evidence", content: <EvidenceDrawer state={state.evidence} disabled={!state.view || state.loading || !!preview} onOpen={() => void state.showEvidence()} onClose={state.closeEvidence} /> },
    { id: "threat", label: "Threats", content: <ThreatToggle enabled={threats} toggle={() => setThreats(value => !value)} {...threat} /> },
    { id: "human", label: "Human move", content: <HumanVsEngine maia={state.health?.maia} fen={state.view?.fen} lines={state.analysis.lines} disabled={state.loading || !!preview} paused={!state.analysisEnabled} /> },
    { id: "fen", label: "Position tools", content: <div className="under-columns">
      <section className="panel" aria-label="Play a move">
        <form className="move-form" onSubmit={e => {
          e.preventDefault();
          const move = state.view?.legalMoves.find(m => m.uci === moveText.trim() || m.san === moveText.trim());
          if (!move) { setMoveError("Choose a legal SAN or UCI move from this position."); return; }
          setMoveError(""); setMoveText(""); void state.playMove(move.uci);
        }}>
          <label htmlFor="move-input">Play SAN or UCI</label><div className="button-row"><input id="move-input" aria-invalid={!!moveError} aria-describedby={moveError ? "move-error" : undefined} disabled={!!preview || state.loading} value={moveText} onChange={e => setMoveText(e.target.value)} placeholder="e4 or e2e4" autoComplete="off" /><button disabled={state.loading || !view || !!preview} className="primary">Play</button></div>
        </form>
        {moveError && <p id="move-error" role="alert" className="error">{moveError}</p>}
        <dl className="material-row" aria-label="Material"><div><dt>White material</dt><dd>{view?.material.white ?? "—"}</dd></div><div><dt>Black material</dt><dd>{view?.material.black ?? "—"}</dd></div></dl>
      </section>
      <FenInput />
      <section className="panel" aria-label="Annotate move"><h2>Annotate</h2><MoveAnnotations /></section>
      <section className="panel" aria-label="PGN"><h2>PGN</h2><PgnTools /><p className="muted">Positions stay on this machine. Engine lines are computed locally.</p></section>
    </div> },
  ];
  return <MovePreviewProvider orientation={orientation}><BoardFrame page="analyze" title="Explore a position." label="Position" openTab={openTab} onOpenTab={setOpenTab} tabs={tabs}
    notice={state.health && !state.health.ok && <div className="offline" role="status"><span className="status-dot" />Stockfish offline. The board and FEN import are ready to use.<details><summary>Engine details</summary><p>{state.health.engine.error ?? "Run bun run doctor to check local services."}</p></details></div>}
    top={<>{strip(orientation === "w" ? "b" : "w")}<OpeningName /></>} bottom={strip(orientation)}
    evalBar={<EvalBar score={state.analysis.score} orientation={orientation} loading={state.analysis.status === "loading"} settled={state.analysis.status === "done"} />}
    board={view ? <Board board={view.board} orientation={orientation} legalMoves={view.legalMoves} turn={view.turn}
      {...(last ? { lastMove: last } : {})}
      {...(view.status.check ? { check: view.pieces.find(p => p.type === "k" && p.color === view.turn)!.sq } : {})}
      highlights={!preview ? highlight?.squares ?? [] : []}
      arrows={!preview ? [...(highlight?.arrows.map(arrow => ({ ...arrow, kind: "claim" as const })) ?? (state.hover ? [{ from: state.hover.move.from, to: state.hover.move.to }] : [])), ...(threats && threat.probe?.real && threat.probe.threatMove ? [{ from: threat.probe.threatMove.from, to: threat.probe.threatMove.to, kind: "threat" as const }] : [])] : []}
      bestMove={!preview && bestUci ? { from: bestUci.slice(0, 2) as Square, to: bestUci.slice(2, 4) as Square } : null}
      overlay={badge && <ExplainBadge spot={badge} orientation={orientation} onExplain={() => explainFromBadge(setOpenTab)} />}
      interactive={!state.loading && !preview} onMove={uci => { setMoveError(""); void state.playMove(uci); }} /> : <div className="board-loading">Loading board…</div>}
    tools={<>
      <EngineHeader label="Evaluation for White" score={state.analysis.score} depth={state.analysisEnabled ? state.analysis.depth : null}
        status={!state.analysisEnabled ? "Engine off" : state.analysis.status === "loading" ? "searching" : state.analysis.nps ? `${Math.round(state.analysis.nps / 1000)}k nodes/s` : undefined}
        toggle={{ enabled: state.analysisEnabled, onChange: () => state.setAnalysisEnabled(!state.analysisEnabled) }} />
      <PvLines lines={state.analysis.lines} loading={state.analysis.status === "loading"} disabled={state.loading || !!preview} onHover={state.setHover}
        onPlay={uci => { state.setHover(null); void state.playMove(uci); }} {...(state.analysis.fen ? { fen: state.analysis.fen } : {})} />
      {state.analysis.terminal && <p role="status" className="tools-note">{state.analysis.terminal === "checkmate" ? "Checkmate" : "Stalemate"} · no engine search needed.</p>}
      {state.analysis.error && <p className="error tools-note" role="alert">{state.analysis.error} <button onClick={state.startAnalysis}>Retry</button></p>}
      {preview && <div className="preview-controls" role="region" aria-label="PV preview">
        <span aria-live="polite">Preview · {preview.ply}/{preview.line.pvUci.length}{preview.loading ? " · Loading…" : ""}</span>
        <button disabled={preview.ply === 0} onClick={() => void state.stepPreview(-1)} aria-label="Previous PV move">←</button><button disabled={preview.ply === preview.line.pvUci.length} onClick={() => void state.stepPreview(1)} aria-label="Next PV move">→</button><button onClick={state.exitPreview}>Exit (Esc)</button>
        {preview.error && <p className="error" role="alert">{preview.error}</p>}
      </div>}
      <TreeMoveTable label="Move history by ply" rows={rows} atStart={state.cursor === 0} onSelect={path => void useStore.getState().goToNode(path)} onStart={() => go(0)} empty="Your moves will appear here." startLabel="Start position" />
      {view?.status.fiftyMove && <p className="notice tools-note">Fifty-move rule: the halfmove clock is at least 100.</p>}
      {state.error && <div className="error tools-note" role="alert">{state.error} <button onClick={() => go(state.cursor)}>Retry position</button></div>}
      <p className="sr-only" aria-live="polite">{last ? `${last.san} played. ${status}` : status}</p>
    </>}
    controls={<ControlBar onFlip={flip} nav={{ first: () => go(0), prev: () => void state.step(-1), next: () => void state.step(1), last: () => go(state.history.length), canPrev: !state.loading && state.cursor > 0, canNext: !state.loading && state.cursor < state.history.length }}
      menu={<>
        <button onClick={engineToggle}>{!state.analysisEnabled ? "Enable analysis" : state.analysis.status === "loading" ? "Stop analysis" : "Analyze again"}</button>
        <button aria-pressed={threats} onClick={() => setThreats(value => !value)}>{threats ? "Hide" : "Show"} threat arrow</button>
        <a href={`#/socratic?fen=${encodeURIComponent(state.view?.fen ?? state.initialFen)}`}>Guess from this position</a>
        <button onClick={() => { setOpenTab("fen"); setFocusFen(true); }}>Load FEN…</button>
        <button onClick={() => useReviewStore.getState().openImport()}>Import game…</button>
        <button disabled={state.loading} onClick={() => void state.reset()}>Reset board</button>
      </>} />} /></MovePreviewProvider>;
}
