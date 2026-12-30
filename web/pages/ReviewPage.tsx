import { useEffect, useState } from "react";
import type { Line, ReviewPly } from "../../shared/types";
import { deckApi } from "../api/deck";
import { EvalBar } from "../components/EvalBar";
import { EvalGraph } from "../components/EvalGraph";
import { BoardFrame, ControlBar, EngineHeader, formatMoves, PlayerStrip, type FrameTab } from "../components/frame/BoardFrame";
import { MoveList, REVIEW_GLYPH } from "../components/MoveList";
import type { Square } from "../../shared/types";
import { LunaPanel } from "../components/LunaPanel";
import { moveTopic } from "../components/lunaTopics";
import { PvLines } from "../components/PvLines";
import { Board } from "../components/board/Board";
import { ExplainBadge, explainFromBadge, lastMoveBadge } from "../components/board/ExplainBadge";
import { useShortcuts } from "../hooks/shortcuts";
import { useEnginePrefs } from "../state/enginePrefs";
import { useBoardOrientation } from "../state/orientation";
import { recallAnalysis } from "../state/analysisMemory";
import { useReviewStore } from "../state/review";
import { exploreGamePly, exploreLastMove, explorePlayed, useExploreStore } from "../state/explore";

const label = (ply: ReviewPly) => ply.classification.replace("_", " ");
export function ReviewPage({ id }: { id: string }) {
  const engine = useEnginePrefs();
  const state = useReviewStore();
  const [line, setLine] = useState<Line | null>(null), [hover, setHover] = useState<Line | null>(null);
  const [makingCards, setMakingCards] = useState(false), [cardMessage, setCardMessage] = useState("");
  const [openTab, setOpenTab] = useState<string | null>(null);
  useEffect(() => { setCardMessage(""); }, [id]);
  useEffect(() => { useExploreStore.getState().exit(); void useReviewStore.getState().load(id); return () => { useReviewStore.getState().stop(); useExploreStore.getState().exit(); }; }, [id]);
  // Side lines are ephemeral: a private tree in the explore store; the stored review is never modified.
  const explore = useExploreStore(), exploring = explore.active, onGamePly = exploreGamePly(explore), inSideLine = exploring && onGamePly === null;
  useEffect(() => { if (onGamePly !== null && onGamePly !== useReviewStore.getState().selectedPly) void useReviewStore.getState().select(onGamePly); }, [onGamePly]);
  const { review, game } = state, total = game?.plies.length ?? 0, view = exploring ? explore.view : state.view;
  useEffect(() => { setLine(null); setHover(null); }, [state.selectedPly, view?.fen]);
  const { orientation, flip } = useBoardOrientation("review", { side: review?.side ?? game?.side });
  // Selecting a game ply from the graph, moments or controls leaves any side line.
  const select = (ply: number) => { useExploreStore.getState().exit(); void useReviewStore.getState().select(Math.max(0, Math.min(total, ply))); };
  const backToGame = () => { const root = useExploreStore.getState().rootPly; select(root); };
  const back = () => {
    const x = useExploreStore.getState();
    if (x.active) { void x.step(-1); return; }
    x.exit(); void useReviewStore.getState().step(-1); // exit also cancels a best move still being looked for
  };
  // Forward follows the game; past its last move, and at the end of a side line, it plays Stockfish's best move.
  const forward = () => {
    const x = useExploreStore.getState(), { game, review, selectedPly } = useReviewStore.getState();
    if (!game) return;
    if (!x.active && selectedPly < game.plies.length) { void useReviewStore.getState().step(1); return; }
    const stored = review?.plies.find(p => p.ply === selectedPly)?.afterAnalysis;
    void x.forward({ game, ply: selectedPly, known: stored?.lines.length ? stored : null });
  };
  const toEnd = (end: boolean) => { const x = useExploreStore.getState(); if (x.active) void x.goTo(end ? x.line.length : 0); else select(end ? total : 0); };
  const playOnBoard = async (uci: string) => {
    const x = useExploreStore.getState();
    if (x.active) { await x.play(uci); return; }
    if (!game) return;
    const ply = useReviewStore.getState().selectedPly;
    if (!await x.begin(game, ply, uci)) select(ply + 1);
  };
  useShortcuts({ previous: back, next: forward, start: () => toEnd(false), end: () => toEnd(true), flip,
    explain: () => { setOpenTab("explain"); document.querySelector<HTMLButtonElement>("#under-explain [data-explain-action]")?.click(); },
    escape: () => { if (useExploreStore.getState().active) backToGame(); else if (review && ["queued", "running"].includes(review.status)) void state.cancel(); } });
  const selected = inSideLine ? undefined : review?.plies.find(p => p.ply === state.selectedPly), last = exploring ? exploreLastMove(explore) : game?.plies[state.selectedPly - 1];
  const running = review && ["queued", "running"].includes(review.status);
  const analysis = inSideLine ? (view && recallAnalysis(view.fen)) ?? undefined : selected?.afterAnalysis ?? (state.selectedPly === 0 ? review?.plies[0]?.analysis : undefined);
  const shown = hover ?? line, canLast = exploring ? explore.cursor < explore.line.length : state.selectedPly < total;
  // The explain badge follows the Explanation tab: only reviewed game moves, never while a PV preview or side-line move loads.
  const badge = lastMoveBadge(selected ? last : null, review?.id !== id || explore.loading || !!line);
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
  // A reviewed move is judged from the position before it, as is a side-line move; the start position has no move.
  const before = selected && game?.plies[state.selectedPly - 2], [moved, earlier] = exploring ? explorePlayed(explore, 2) : [];
  const lunaPanel = selected
    ? <LunaPanel key="move" fen={selected.fenBefore} lastMove={before ? { fenBefore: before.fenBefore, uci: before.uci } : undefined} orientation={orientation} disabled={review?.id !== id}
        topic={moveTopic({ san: selected.san, by: selected.color, verdict: selected.classification })} />
    : <LunaPanel key="board" fen={view?.fen} lastMove={moved && { fenBefore: moved.fenBefore, uci: moved.uci }} orientation={orientation} disabled={explore.loading}
        topic={moved && view ? moveTopic({ san: moved.san, by: view.turn === "w" ? "b" : "w", at: { fen: moved.fenBefore, lastMove: earlier && { fenBefore: earlier.fenBefore, uci: earlier.uci } } }) : undefined} />;
  const tabs: FrameTab[] = [
    { id: "explain", label: "Insights", content: lunaPanel },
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
    evalBar={<EvalBar score={analysis?.score ?? null} orientation={orientation} loading={explore.searching} />}
    board={view ? <Board board={view.board} orientation={orientation} turn={view.turn} legalMoves={view.legalMoves}
      overlay={badge && <ExplainBadge spot={badge} orientation={orientation} onExplain={() => explainFromBadge(setOpenTab)} />}
      interactive={!!game && !explore.loading} onMove={uci => void playOnBoard(uci)} {...(last ? { lastMove: last } : {})}
      moveTile={!inSideLine && last && selected && REVIEW_GLYPH[selected.classification] ? { square: last.uci.slice(2, 4) as Square, glyph: REVIEW_GLYPH[selected.classification], tone: selected.classification } : undefined}
      arrows={shown ? [{ from: shown.move.from, to: shown.move.to }] : []} /> : <div className="board-loading">Loading board…</div>}
    tools={<>
      <EngineHeader label="Evaluation for White" score={analysis?.score ?? null} depth={analysis ? analysis.depth : null} status={explore.searching ? "playing best move…" : running ? `reviewing ${review.progress.done}/${review.progress.total}` : review ? "game review" : "loading"} />
      {running && <div className="review-progress tools-note" role="status">{review.status} · {review.progress.done}/{review.progress.total}<progress max={Math.max(1, review.progress.total)} value={review.progress.done} aria-label="Review progress" /><button onClick={() => void state.cancel()}>Cancel</button></div>}
      {review?.error && <p className="error tools-note" role="alert">{review.error}</p>}
      {exploring && <div className="explore-note tools-note" role="status"><span>{inSideLine ? "Exploring a side line · not part of the reviewed game · → plays the best move" : "Side lines open · play a move to branch"}</span>
        <button type="button" className="small" onClick={backToGame}>Back to game</button></div>}
      {explore.error && <p className="error tools-note" role="alert">{explore.error}</p>}
      <p className="review-result tools-note" role="status" aria-label="Move result">{inSideLine ? "Side line moves are not graded. Back to game returns to the reviewed move." : selected ? <><strong>{last?.san} · {label(selected)}</strong> · {selected.loss.toFixed(1)} lost · Best <strong>{selected.bestMove.san}</strong>{selected.flags.length ? " · Missed mate" : ""}</> : state.selectedPly ? "Awaiting review of this move." : "Starting position · select a move to see its result."}</p>
      <PvLines max={engine.multipv} lines={analysis?.lines ?? []} loading={(!!running || explore.searching) && !analysis} disabled={!analysis} onHover={setHover} onPreview={next => setLine(current => current?.rank === next.rank ? null : next)} />
      {game && <MoveList initialFen={game.initialFen} plies={game.plies} reviewed={review?.plies ?? []}
        current={exploring ? explore.line.slice(0, explore.cursor) : game.plies.slice(0, state.selectedPly).map(p => p.uci)} {...(exploring ? { tree: explore.tree } : {})}
        onSelect={path => { if (useExploreStore.getState().active) void useExploreStore.getState().goToNode(path); else select(path.length); }}
        onStart={() => { if (useExploreStore.getState().active) void useExploreStore.getState().goToNode([]); else select(0); }} />}
      {cardMessage && <p role="status" className="tools-note">{cardMessage}</p>}
    </>}
    controls={<ControlBar onFlip={flip} nav={{ first: () => toEnd(false), prev: back, next: forward, last: () => toEnd(true),
      canPrev: exploring ? explore.cursor > 0 : state.selectedPly > 0, canNext: canLast || !!view?.legalMoves.length && !explore.searching, canLast }}
      menu={<>
        <button disabled={review?.id !== id || review?.status !== "done" || makingCards} onClick={() => void makeCards()}>{makingCards ? "Making cards…" : "Make deck cards"}</button>
        <a href="#/train">Open blunder deck</a>
        {review?.status === "done" && <a href={`#/socratic?reviewId=${encodeURIComponent(id)}`}>Train this game</a>}
        {selected && ["mistake", "blunder"].includes(selected.classification) && <a href={`#/socratic?reviewId=${encodeURIComponent(id)}&ply=${selected.ply}`}>Guess this move</a>}
        {running && <button onClick={() => void state.cancel()}>Cancel review</button>}
      </>} />} />;
}
