import { request } from "../api/client";
import { analysisResultSchema } from "../../shared/schemas";
import type { Score } from "../../shared/types";
import { EvalBar } from "../components/EvalBar";
import { AppHeader } from "../components/AppHeader";
import { boardOrientation, useSettingsStore } from "../state/settings";
import { useShortcuts } from "../hooks/shortcuts";
import { useEffect, useState } from "react";
import { Board } from "../components/board/Board";
import { DeckPanel } from "../components/DeckPanel";
import { useTrainStore } from "../state/train";
export function TrainPage() {
  const orientationPreference = useSettingsStore(s => s.settings.orientation);
  const state = useTrainStore(), [flipped, setFlipped] = useState(false);
  useEffect(() => { void useTrainStore.getState().load(); return () => useTrainStore.getState().stop(); }, []);
  const view = state.view, turn = view?.turn ?? "w", orientation = boardOrientation(orientationPreference, turn, flipped);
  const [score, setScore] = useState<Score | null>(null);
  useEffect(() => {
    setScore(null);
    if (!state.result || !view) return;
    const controller = new AbortController();
    void request("/api/analyze", analysisResultSchema, controller.signal, { fen: view.fen, depth: 8, multipv: 1 })
      .then(result => { if (!controller.signal.aborted) setScore(result.score); }).catch(() => {});
    return () => controller.abort();
  }, [state.result, view?.fen]);
  const guess = view?.legalMoves.find(m => m.uci === state.guess);
  useShortcuts();
  return <main className="learning-page" id="main-content" tabIndex={-1}><AppHeader page="train" />
    <div className="intro"><span className="eyebrow">Practice your own positions</span><h1>Your blunder deck.</h1><p>Recall the move. Build the habit.</p></div>
    <div className="workspace"><section className="board-column" aria-label="Training position">
      <div className="board-evaluation"><EvalBar score={state.result ? score : null} orientation={orientation} loading={false} />{view ? <Board key={state.current?.id} board={view.board} turn={turn} orientation={orientation} legalMoves={view.legalMoves} interactive={!state.loading && !state.grading && !state.result} onMove={state.choose}
        arrows={state.result ? [{ from: state.result.answer.bestMove.from, to: state.result.answer.bestMove.to }] : []} /> : <div className="board-loading">{state.loading ? "Loading position…" : "Your next position will appear here."}</div>}</div>
      <div className="board-toolbar"><button data-flip-board aria-keyshortcuts="F" onClick={() => setFlipped(v => !v)}>Flip board</button>{!state.result && <span aria-live="polite">{guess ? `Your move: ${guess.san}` : "Choose your move"}</span>}</div>
    </section><aside>{state.current && <a href={`#/socratic?cardId=${encodeURIComponent(state.current.id)}`}>Practise this card with hints</a>}<DeckPanel card={state.current} view={view} guess={state.guess} result={state.result} stats={state.stats} loading={state.loading} grading={state.grading} error={state.error} choose={state.choose} grade={() => void state.grade()} next={() => void state.nextCard()} /></aside></div>
  </main>;
}
