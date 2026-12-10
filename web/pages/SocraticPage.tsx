import { EvalBar } from "../components/EvalBar";
import { LessonTabs } from "../components/LessonTabs";
import { AppHeader } from "../components/AppHeader";
import { boardOrientation, useSettingsStore } from "../state/settings";
import { useShortcuts } from "../hooks/shortcuts";
import { useEffect, useState } from "react";
import { START_FEN } from "../../shared/constants";
import type { Claim, SocraticStart } from "../../shared/types";
import { Board } from "../components/board/Board";
import { NarrationPanel } from "../components/NarrationPanel";
import { SocraticPanel } from "../components/SocraticPanel";
import { useSocraticStore } from "../state/socratic";
import { useStore } from "../state/store";
export function SocraticPage({ query = "" }: { query?: string }) {
  const orientationPreference = useSettingsStore(s => s.settings.orientation);
  const params = new URLSearchParams(query), state = useSocraticStore();
  const [source, setSource] = useState<SocraticStart["source"]>(params.has("reviewId") ? "review" : params.has("cardId") ? "card" : "board");
  const [fen, setFen] = useState(params.get("fen") ?? useStore.getState().view?.fen ?? START_FEN);
  const [reviewId, setReviewId] = useState(params.get("reviewId") ?? ""), [ply, setPly] = useState(params.get("ply") ?? "");
  const [cardId, setCardId] = useState(params.get("cardId") ?? ""), [flipped, setFlipped] = useState(false);
  const [highlight, setHighlight] = useState<Claim | null>(null);
  useEffect(() => { useSocraticStore.getState().stop(); return () => useSocraticStore.getState().stop(); }, []);
  useEffect(() => { setHighlight(null); }, [state.round?.handleId]);
  const view = state.round?.position, turn = view?.turn ?? "w", orientation = boardOrientation(orientationPreference, turn, flipped);
  const ownMove = view?.legalMoves.find(m => m.uci === state.guess);
  const hintSquares = state.status === "asking" ? state.hints.flatMap(h => h.highlight) : [];
  useShortcuts();
  return <main className="learning-page" id="main-content" tabIndex={-1}>
    <AppHeader page="socratic" />
    <div className="intro"><span className="eyebrow">Think before the reveal</span><h1>Find your move.</h1><p>Three optional hints. One confirmed guess.</p></div>
    <div className="workspace"><section className="board-column" aria-label="Socratic position">
      <div className="board-evaluation"><EvalBar score={state.status === "revealed" ? state.result?.lines[0]?.score ?? null : null} orientation={orientation} loading={false} />{view ? <Board key={state.round!.handleId} board={view.board} legalMoves={view.legalMoves} turn={turn} orientation={orientation}
        highlights={highlight?.squares ?? hintSquares} interactive={state.status === "asking" && !state.busy && !state.confirmed} onMove={state.choose}
        arrows={highlight?.arrows.map(arrow => ({ ...arrow, kind: "claim" as const })) ?? (state.result ? [{ from: state.result.bestMove.from, to: state.result.bestMove.to }] : ownMove ? [{ from: ownMove.from, to: ownMove.to }] : [])} /> : <div className="board-loading">Start a round to see your position.</div>}</div>
      <div className="board-toolbar"><button data-flip-board aria-keyshortcuts="F" onClick={() => setFlipped(v => !v)}>Flip board</button>{view && <span>{turn === "w" ? "White" : "Black"} to move</span>}</div>
    </section><aside>
      {state.status === "idle" && <section className="panel" aria-label="Socratic source"><h2>Choose a position</h2>
        <form onSubmit={e => {
          e.preventDefault();
          const input: SocraticStart = source === "board" ? { source, fen } : source === "review" ? { source, reviewId, ...(ply ? { ply: Number(ply) } : {}) } : { source, ...(cardId ? { cardId } : {}) };
          void state.start(input);
        }}>
          <label>Position source <select value={source} onChange={e => setSource(e.target.value as SocraticStart["source"])}><option value="board">Current board / FEN</option><option value="review">Review mistake</option><option value="card">Due card</option></select></label>
          {source === "board" && <label>Canonical FEN<textarea value={fen} onChange={e => setFen(e.target.value)} required /></label>}
          {source === "review" && <><label>Review ID<input value={reviewId} onChange={e => setReviewId(e.target.value)} required /></label><label>Ply (optional)<input type="number" min="1" step="1" value={ply} onChange={e => setPly(e.target.value)} /></label><p>Without a ply, practise the reviewed mistake with the largest loss.</p></>}
          {source === "card" && <><label>Due card ID (optional)<input value={cardId} onChange={e => setCardId(e.target.value)} /></label><p>Practice leaves the card's deck schedule unchanged.</p></>}
          <button className="primary">Start round</button>
        </form>
      </section>}
      <LessonTabs key={state.round?.handleId ?? "idle"} summary={<SocraticPanel state={state} />} explanation={state.status === "revealed" && state.round ? <NarrationPanel compact fen={view?.fen} disabled={false} onHighlight={setHighlight} socratic={{ handleId: state.round.handleId }} /> : undefined} />
    </aside></div>
  </main>;
}
