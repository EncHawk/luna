import type { Claim } from "../../shared/types";
import { NarrationPanel } from "../components/NarrationPanel";
import { useEffect, useState } from "react";
import { useReviewStore } from "../state/review";
import { Board } from "../components/board/Board";
import { EvalGraph } from "../components/EvalGraph";
import { MoveList } from "../components/MoveList";
import { deckApi } from "../api/deck";
export function ReviewPage({ id }: { id: string }) {
  const state = useReviewStore(), [flipped, setFlipped] = useState(false);
  const [highlight, setHighlight] = useState<Claim | null>(null);
  const [makingCards, setMakingCards] = useState(false), [cardMessage, setCardMessage] = useState("");
  useEffect(() => { setCardMessage(""); }, [id]);
  useEffect(() => { void useReviewStore.getState().load(id); return () => useReviewStore.getState().stop(); }, [id]);
  useEffect(() => {
    const key = (event: KeyboardEvent) => {
      if (event.target instanceof HTMLElement && event.target.matches("input,textarea,select")) return;
      const current = useReviewStore.getState(), total = current.game?.plies.length ?? 0;
      const target = ({ ArrowLeft: Math.max(0, current.selectedPly - 1), ArrowRight: Math.min(total, current.selectedPly + 1), ArrowUp: 0, ArrowDown: total } as Record<string, number>)[event.key];
      if (target !== undefined) { event.preventDefault(); void current.select(target); }
    }; window.addEventListener("keydown", key); return () => window.removeEventListener("keydown", key);
  }, []);
  const { review, game, view } = state, selected = review?.plies.find(p => p.ply === state.selectedPly), last = game?.plies[state.selectedPly - 1];
  const running = review && ["queued", "running"].includes(review.status);
  return <main><header className="app-header"><a className="brand" href="#/analyze">♞ Talking Stockfish</a><a href="#/train">Train</a><button onClick={state.openImport}>Import game</button></header>
    <div className="intro"><span className="eyebrow">Game review</span><h1>{game ? `${game.white} · ${game.black}` : "Loading review…"}</h1><p>{game?.result} · {game?.plyCount ?? 0} plies</p></div>
    {state.error && <p role="alert" className="error">{state.error} <button onClick={() => void state.load(id)}>Retry review</button></p>}
    {review && <section className="panel" aria-label="Review progress"><p role="status">{review.status} · {review.progress.done} / {review.progress.total} plies</p><progress max={Math.max(1, review.progress.total)} value={review.progress.done} aria-label="Review progress" />{running && <button onClick={() => void state.cancel()}>Cancel review</button>}{review.error && <p className="error" role="alert">{review.error}</p>}</section>}
    <div className="workspace"><section className="board-column"><h2>Ply {state.selectedPly}{last ? ` · ${last.san}` : " · Starting position"}</h2>
      {view && <Board board={view.board} orientation={flipped ? "b" : "w"} turn={view.turn} legalMoves={[]} highlights={highlight?.squares ?? []} arrows={highlight?.arrows ?? []} interactive={false} onMove={() => {}} {...(last ? { lastMove: last } : {})} />}
      <div className="button-row"><button onClick={() => void state.select(Math.max(0, state.selectedPly - 1))} disabled={!state.selectedPly}>Previous ply</button><button onClick={() => void state.select(state.selectedPly + 1)} disabled={state.selectedPly === game?.plies.length}>Next ply</button><button onClick={() => setFlipped(v => !v)}>Flip board</button></div>
      {selected && ["mistake", "blunder"].includes(selected.classification) && <a href={`#/socratic?reviewId=${encodeURIComponent(id)}&ply=${selected.ply}`}>Guess from this mistake</a>}
      {selected && <p>{selected.classification.replace("_", " ")} · {selected.loss.toFixed(1)} points lost · Best: {selected.bestMove.san}{selected.flags.length ? " · Missed mate" : ""}</p>}
      <div className="button-row"><button disabled={review?.id !== id || review?.status !== "done" || makingCards} onClick={async () => {
        setMakingCards(true); setCardMessage("");
        try { const result = await deckApi.fromReview(id); setCardMessage(`${result.created} cards created · ${result.skipped} already in your deck`); }
        catch (error) { setCardMessage(error instanceof Error ? error.message : String(error)); }
        finally { setMakingCards(false); }
      }}>{makingCards ? "Making cards…" : "Make cards"}</button><a href="#/train">Open blunder deck</a><button disabled title="Available in M6">Train on this game</button></div>
      <NarrationPanel fen={selected?.fenBefore} disabled={!selected || review?.id !== id} review={{ id, ply: state.selectedPly }} onHighlight={setHighlight} />
      {cardMessage && <p role="status">{cardMessage}</p>}
    </section><aside>{review && <><section className="panel"><h2>Accuracy</h2><p>White {review.accuracy.white?.toFixed(1) ?? "—"}% · Black {review.accuracy.black?.toFixed(1) ?? "—"}%</p><dl className="classification-counts">{Object.entries(review.counts).map(([name, count]) => <div key={name}><dt>{name.replace("_", " ")}</dt><dd>{count}</dd></div>)}</dl></section>
      <EvalGraph plies={review.plies} total={review.progress.total} selectedPly={state.selectedPly} onSelect={ply => void state.select(ply)} />
      <section className="panel"><h2>Critical moments</h2><ol>{[...review.plies].filter(p => p.loss > 0).sort((a, b) => b.loss - a.loss || a.ply - b.ply).slice(0, 5).map(p => <li key={p.ply}><button onClick={() => void state.select(p.ply)}>Ply {p.ply}: {p.san} · −{p.loss.toFixed(1)}</button></li>)}</ol></section></>}
      {game && <MoveList plies={game.plies} reviewed={review?.plies ?? []} selectedPly={state.selectedPly} onSelect={ply => void state.select(ply)} />}
    </aside></div></main>;
}
