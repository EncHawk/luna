import { EvalBar } from "../components/EvalBar";
import { AppHeader } from "../components/AppHeader";
import { boardOrientation, useSettingsStore } from "../state/settings";
import { useShortcuts } from "../hooks/shortcuts";
import type { Claim } from "../../shared/types";
import { NarrationPanel } from "../components/NarrationPanel";
import { useEffect, useState } from "react";
import { useReviewStore } from "../state/review";
import { Board } from "../components/board/Board";
import { EvalGraph } from "../components/EvalGraph";
import { MoveList } from "../components/MoveList";
import { deckApi } from "../api/deck";
export function ReviewPage({ id }: { id: string }) {
  const orientationPreference = useSettingsStore(s => s.settings.orientation);
  const state = useReviewStore(), [flipped, setFlipped] = useState(false);
  const [highlight, setHighlight] = useState<Claim | null>(null);
  const [makingCards, setMakingCards] = useState(false), [cardMessage, setCardMessage] = useState("");
  useEffect(() => { setCardMessage(""); }, [id]);
  useEffect(() => { void useReviewStore.getState().load(id); return () => useReviewStore.getState().stop(); }, [id]);
  useShortcuts({ previous: () => void state.select(Math.max(0, state.selectedPly - 1)), next: () => void state.select(state.selectedPly + 1), start: () => void state.select(0), end: () => void state.select(state.game?.plies.length ?? 0), escape: () => { if (state.review && ["queued", "running"].includes(state.review.status)) void state.cancel(); } });
  const { review, game, view } = state, selected = review?.plies.find(p => p.ply === state.selectedPly), last = game?.plies[state.selectedPly - 1];
  const running = review && ["queued", "running"].includes(review.status);
  const orientation = boardOrientation(orientationPreference, view?.turn ?? "w", flipped);
  return <main className="review-page" id="main-content" tabIndex={-1}><AppHeader page="review" />
    <div className="intro"><span className="eyebrow">Game review</span><h1>{game ? `${game.white} · ${game.black}` : "Loading review…"}</h1><p>{game?.result} · {game?.plyCount ?? 0} plies</p></div>
    {state.error && <p role="alert" className="error">{state.error} <button onClick={() => void state.load(id)}>Retry review</button></p>}
    <div className="workspace"><section className="board-column"><h2 aria-live="polite">Ply {state.selectedPly}{last ? ` · ${last.san}` : " · Starting position"}</h2>
      <div className="board-evaluation"><EvalBar score={selected?.afterAnalysis.score ?? (state.selectedPly === 0 ? review?.plies[0]?.analysis.score : null) ?? null} orientation={orientation} loading={false} />{view && <Board board={view.board} orientation={orientation} turn={view.turn} legalMoves={[]} highlights={highlight?.squares ?? []} arrows={highlight?.arrows.map(arrow => ({ ...arrow, kind: "claim" as const })) ?? []} interactive={false} onMove={() => {}} {...(last ? { lastMove: last } : {})} />}</div>
      <div className="button-row review-navigation"><button onClick={() => void state.select(Math.max(0, state.selectedPly - 1))} disabled={!state.selectedPly}>Previous ply</button><button onClick={() => void state.select(state.selectedPly + 1)} disabled={state.selectedPly === game?.plies.length}>Next ply</button><button data-flip-board aria-keyshortcuts="F" onClick={() => setFlipped(v => !v)}>Flip board</button>
        <select aria-label="Critical moments" value="" onChange={event => { if (event.target.value) void state.select(Number(event.target.value)); }}><option value="">Critical moments</option>{review?.plies.filter(p => p.loss > 0).sort((a, b) => b.loss - a.loss || a.ply - b.ply).slice(0, 5).map(p => <option key={p.ply} value={p.ply}>Ply {p.ply}: {p.san} · −{p.loss.toFixed(1)}</option>)}</select>
      </div>
      {review && <details className="review-overview"><summary>Game overview · White {review.accuracy.white?.toFixed(1) ?? "—"}% · Black {review.accuracy.black?.toFixed(1) ?? "—"}%</summary>
        <dl className="classification-counts">{Object.entries(review.counts).map(([name, count]) => <div key={name}><dt>{name.replace("_", " ")}</dt><dd>{count}</dd></div>)}</dl>
        <EvalGraph plies={review.plies} total={review.progress.total} selectedPly={state.selectedPly} onSelect={ply => void state.select(ply)} />
      </details>}
    </section><aside>
      {running && <div className="review-progress" role="status">{review.status} · {review.progress.done}/{review.progress.total}<progress max={Math.max(1, review.progress.total)} value={review.progress.done} aria-label="Review progress" /><button onClick={() => void state.cancel()}>Cancel review</button></div>}
      {review?.error && <p className="error" role="alert">{review.error}</p>}
      <div className="review-result" role="status" aria-label="Move result">{selected ? <><strong>{selected.classification.replace("_", " ")}</strong> · {selected.loss.toFixed(1)} points lost · Best: <strong>{selected.bestMove.san}</strong>{selected.flags.length ? " · Missed mate" : ""}</> : "Select a move to see its result and explanation."}</div>
      <div className="button-row review-actions"><button disabled={review?.id !== id || review?.status !== "done" || makingCards} onClick={async () => {
        setMakingCards(true); setCardMessage("");
        try { const result = await deckApi.fromReview(id); setCardMessage(`${result.created} cards created · ${result.skipped} already in your deck`); }
        catch (error) { setCardMessage(error instanceof Error ? error.message : String(error)); }
        finally { setMakingCards(false); }
      }}>{makingCards ? "Making cards…" : "Make cards"}</button><a href="#/train">Open deck</a>{review?.status === "done" && <a href={`#/socratic?reviewId=${encodeURIComponent(id)}`}>Train game</a>}{selected && ["mistake", "blunder"].includes(selected.classification) && <a href={`#/socratic?reviewId=${encodeURIComponent(id)}&ply=${selected.ply}`}>Guess move</a>}</div>
      <NarrationPanel compact fen={selected?.fenBefore} disabled={!selected || review?.id !== id} review={{ id, ply: state.selectedPly }} onHighlight={setHighlight} />
      {cardMessage && <p role="status">{cardMessage}</p>}
      {game && <MoveList plies={game.plies} reviewed={review?.plies ?? []} selectedPly={state.selectedPly} onSelect={ply => void state.select(ply)} />}
    </aside></div></main>;
}
