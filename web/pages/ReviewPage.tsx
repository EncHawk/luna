import { useEffect, useState } from "react";
import type { Claim, Line, ReviewPly } from "../../shared/types";
import { deckApi } from "../api/deck";
import { EvalBar } from "../components/EvalBar";
import { EvalGraph } from "../components/EvalGraph";
import { BoardFrame, ControlBar, EngineHeader, formatMoves, PlayerStrip, type FrameTab } from "../components/frame/BoardFrame";
import { MoveList } from "../components/MoveList";
import { NarrationPanel } from "../components/NarrationPanel";
import { PvLines } from "../components/PvLines";
import { Board } from "../components/board/Board";
import { useShortcuts } from "../hooks/shortcuts";
import { useBoardOrientation } from "../state/orientation";
import { useReviewStore } from "../state/review";

const label = (ply: ReviewPly) => ply.classification.replace("_", " ");
export function ReviewPage({ id }: { id: string }) {
  const state = useReviewStore();
  const [highlight, setHighlight] = useState<Claim | null>(null), [line, setLine] = useState<Line | null>(null), [hover, setHover] = useState<Line | null>(null);
  const [makingCards, setMakingCards] = useState(false), [cardMessage, setCardMessage] = useState("");
  const [openTab, setOpenTab] = useState<string | null>(null);
  useEffect(() => { setCardMessage(""); }, [id]);
  useEffect(() => { void useReviewStore.getState().load(id); return () => useReviewStore.getState().stop(); }, [id]);
  useEffect(() => { setLine(null); setHover(null); }, [state.selectedPly]);
  const { review, game, view } = state, total = game?.plies.length ?? 0;
  const { orientation, flip } = useBoardOrientation("review", { side: review?.side ?? game?.side });
  const select = (ply: number) => void useReviewStore.getState().select(Math.max(0, Math.min(total, ply)));
  useShortcuts({ previous: () => void useReviewStore.getState().step(-1), next: () => void useReviewStore.getState().step(1), start: () => select(0), end: () => select(total), flip,
    explain: () => { setOpenTab("explain"); document.querySelector<HTMLButtonElement>("#under-explain [data-explain-action]")?.click(); },
    escape: () => { if (review && ["queued", "running"].includes(review.status)) void state.cancel(); } });
  const selected = review?.plies.find(p => p.ply === state.selectedPly), last = game?.plies[state.selectedPly - 1];
  const running = review && ["queued", "running"].includes(review.status);
  const analysis = selected?.afterAnalysis ?? (state.selectedPly === 0 ? review?.plies[0]?.analysis : undefined);
  const shown = hover ?? line;
  const makeCards = async () => {
    setMakingCards(true); setCardMessage("");
    try { const result = await deckApi.fromReview(id); setCardMessage(`${result.created} cards created · ${result.skipped} already in your deck`); }
    catch (error) { setCardMessage(error instanceof Error ? error.message : String(error)); }
    finally { setMakingCards(false); }
  };
  const strip = (color: "w" | "b") => {
    const name = color === "w" ? game?.white : game?.black, elo = color === "w" ? game?.whiteElo : game?.blackElo, accuracy = review?.accuracy[color === "w" ? "white" : "black"];
    return <PlayerStrip color={color} name={name ?? (color === "w" ? "White" : "Black")} toMove={view?.turn === color}
      detail={[elo, accuracy !== null && accuracy !== undefined ? `${accuracy.toFixed(1)}% accuracy` : null, color === orientation && game?.result ? `Result ${game.result}` : null].filter(Boolean).join(" · ")} />;
  };
  const moments = review?.plies.filter(p => ["inaccuracy", "mistake", "blunder"].includes(p.classification) || p.flags.length).sort((a, b) => b.loss - a.loss || a.ply - b.ply).slice(0, 12).sort((a, b) => a.ply - b.ply) ?? [];
  const pgn = game ? `${Object.entries(game.headers).map(([key, value]) => `[${key} "${value}"]`).join("\n")}\n\n${formatMoves(game.initialFen, game.plies.map(p => p.san))} ${game.result}` : "";
  const tabs: FrameTab[] = [
    { id: "explain", label: "Explanation", content: <NarrationPanel compact fen={selected?.fenBefore} disabled={!selected || review?.id !== id} review={{ id, ply: state.selectedPly }} onHighlight={setHighlight} /> },
    { id: "graph", label: "Accuracy & graph", content: review ? <div className="review-graph">
      <div className="accuracy-row"><span>White <strong>{review.accuracy.white?.toFixed(1) ?? "—"}%</strong></span><span>Black <strong>{review.accuracy.black?.toFixed(1) ?? "—"}%</strong></span>
        <dl className="classification-counts">{Object.entries(review.counts).map(([name, count]) => <div key={name}><dt>{name.replace("_", " ")}</dt><dd>{count}</dd></div>)}</dl></div>
      <EvalGraph plies={review.plies} total={review.progress.total} selectedPly={state.selectedPly} onSelect={select} /></div> : <p>Loading review…</p> },
    { id: "moments", label: "Critical moments", content: moments.length ? <ol className="moment-list" aria-label="Critical moments">{moments.map(p => <li key={p.ply}><button aria-current={p.ply === state.selectedPly ? "step" : undefined} onClick={() => select(p.ply)}>
      {p.ply % 2 ? `${Math.ceil(p.ply / 2)}.` : `${p.ply / 2}…`} {p.san} · {label(p)} −{p.loss.toFixed(1)}</button></li>)}</ol> : <p>{running ? "Critical moments appear as the review finishes." : "No inaccuracies, mistakes or blunders in this game."}</p> },
    { id: "fen", label: "FEN & PGN", content: <div className="under-columns"><section className="panel" aria-label="Current FEN"><h2>FEN</h2><p className="pgn-text">{view?.fen ?? "—"}</p></section><section className="panel" aria-label="Game PGN"><h2>PGN</h2><p className="pgn-text" style={{ whiteSpace: "pre-wrap" }}>{pgn}</p></section></div> },
  ];
  return <BoardFrame page="review" title={game ? `${game.white} · ${game.black}` : "Loading review…"} label="Reviewed position" openTab={openTab} onOpenTab={setOpenTab} tabs={tabs}
    notice={state.error && <p role="alert" className="error">{state.error} <button onClick={() => void state.load(id)}>Retry review</button></p>}
    top={strip(orientation === "w" ? "b" : "w")} bottom={strip(orientation)}
    evalBar={<EvalBar score={analysis?.score ?? null} orientation={orientation} loading={false} />}
    board={view ? <Board board={view.board} orientation={orientation} turn={view.turn} legalMoves={[]} highlights={highlight?.squares ?? []} interactive={false} onMove={() => {}} {...(last ? { lastMove: last } : {})}
      arrows={highlight?.arrows.map(arrow => ({ ...arrow, kind: "claim" as const })) ?? (shown ? [{ from: shown.move.from, to: shown.move.to }] : [])} /> : <div className="board-loading">Loading board…</div>}
    tools={<>
      <EngineHeader label="Evaluation for White" score={analysis?.score ?? null} depth={analysis ? analysis.depth : null} status={running ? `reviewing ${review.progress.done}/${review.progress.total}` : review ? "game review" : "loading"} />
      {running && <div className="review-progress tools-note" role="status">{review.status} · {review.progress.done}/{review.progress.total}<progress max={Math.max(1, review.progress.total)} value={review.progress.done} aria-label="Review progress" /><button onClick={() => void state.cancel()}>Cancel</button></div>}
      {review?.error && <p className="error tools-note" role="alert">{review.error}</p>}
      <p className="review-result tools-note" role="status" aria-label="Move result">{selected ? <><strong>{last?.san} · {label(selected)}</strong> · {selected.loss.toFixed(1)} lost · Best <strong>{selected.bestMove.san}</strong>{selected.flags.length ? " · Missed mate" : ""}</> : state.selectedPly ? "Awaiting review of this move." : "Starting position · select a move to see its result."}</p>
      <PvLines lines={analysis?.lines ?? []} loading={!!running && !analysis} disabled={!analysis} onHover={setHover} onPreview={next => setLine(current => current?.rank === next.rank ? null : next)} />
      {game && <MoveList plies={game.plies} reviewed={review?.plies ?? []} selectedPly={state.selectedPly} onSelect={select} />}
      {cardMessage && <p role="status" className="tools-note">{cardMessage}</p>}
    </>}
    controls={<ControlBar onFlip={flip} nav={{ first: () => select(0), prev: () => void useReviewStore.getState().step(-1), next: () => void useReviewStore.getState().step(1), last: () => select(total), canPrev: state.selectedPly > 0, canNext: state.selectedPly < total }}
      menu={<>
        <button disabled={review?.id !== id || review?.status !== "done" || makingCards} onClick={() => void makeCards()}>{makingCards ? "Making cards…" : "Make deck cards"}</button>
        <a href="#/train">Open blunder deck</a>
        {review?.status === "done" && <a href={`#/socratic?reviewId=${encodeURIComponent(id)}`}>Train this game</a>}
        {selected && ["mistake", "blunder"].includes(selected.classification) && <a href={`#/socratic?reviewId=${encodeURIComponent(id)}&ply=${selected.ply}`}>Guess this move</a>}
        {running && <button onClick={() => void state.cancel()}>Cancel review</button>}
      </>} />} />;
}
