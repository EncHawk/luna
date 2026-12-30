import { useEffect, useState } from "react";
import { analysisResultSchema } from "../../shared/schemas";
import type { AnalysisResult, Line } from "../../shared/types";
import { request } from "../api/client";
import { DeckCard, DeckPatterns } from "../components/DeckPanel";
import { EvalBar } from "../components/EvalBar";
import { BoardFrame, ControlBar, EngineHeader, PlayerStrip, type FrameTab } from "../components/frame/BoardFrame";
import { LunaPanel } from "../components/LunaPanel";
import { moveTopic } from "../components/lunaTopics";
import { PvLines } from "../components/PvLines";
import { Board } from "../components/board/Board";
import { ExplainBadge, explainFromBadge, revealBadge } from "../components/board/ExplainBadge";
import { EngineLineNote, useEngineLine } from "../hooks/engineLine";
import { useShortcuts } from "../hooks/shortcuts";
import { useEnginePrefs } from "../state/enginePrefs";
import { useBoardOrientation } from "../state/orientation";
import { useTrainStore } from "../state/train";

export function TrainPage() {
  const state = useTrainStore(), engine = useEnginePrefs();
  const [openTab, setOpenTab] = useState<string | null>(null);
  useEffect(() => { void useTrainStore.getState().load(); return () => useTrainStore.getState().stop(); }, []);
  const view = state.view, turn = view?.turn ?? "w";
  // The quiz board is oriented once per card: the side to move sits at the bottom.
  const { orientation, flip } = useBoardOrientation("quiz", { turn });
  // No engine request is made before grading, so nothing can leak the answer.
  const [analysis, setAnalysis] = useState<AnalysisResult | null>(null), [line, setLine] = useState<Line | null>(null);
  useEffect(() => {
    setAnalysis(null); setLine(null);
    if (!state.result || !view) return;
    const controller = new AbortController();
    void request("/api/analyze", analysisResultSchema, controller.signal, { fen: view.fen, depth: 8, multipv: engine.multipv })
      .then(result => { if (!controller.signal.aborted) setAnalysis(result); }).catch(() => {});
    return () => controller.abort();
  }, [state.result, view?.fen, engine.multipv]);
  useEffect(() => { if (!state.result && openTab === "explain") setOpenTab(null); }, [state.result, openTab]);
  const explain = () => explainFromBadge(setOpenTab);
  // Once graded, the arrows walk Stockfish's line from the card; before that they do nothing, so nothing leaks.
  const walk = useEngineLine(state.result && view && state.current ? { id: state.current.id, fen: view.fen, best: state.result.answer.bestMove.uci, known: analysis } : null);
  useShortcuts({ flip, explain: () => { if (state.result) explain(); }, previous: walk.prev, next: walk.next, start: walk.start, end: walk.end, escape: walk.exit });
  const badge = revealBadge(state.result?.answer.bestMove, !!state.result && !!state.current && !walk.away);
  const shown = walk.away ? walk.analysis : analysis;
  useEffect(() => { setLine(null); }, [walk.view?.fen]);
  const guess = view?.legalMoves.find(m => m.uci === state.guess), card = state.current, result = state.result;
  const strip = (color: "w" | "b") => <PlayerStrip color={color} name={color === turn ? `You · ${color === "w" ? "White" : "Black"}` : color === "w" ? "White" : "Black"} toMove={(walk.view ?? view)?.turn === color}
    detail={color === turn ? result ? `${result.correct ? "Correct" : "Missed"} · theme ${card?.tags.map(t => t.replaceAll("_", " ")).join(", ")}` : guess ? `Your move: ${guess.san}` : view ? "Choose your move" : "" : ""} />;
  const tabs: FrameTab[] = [
    ...(result && card ? [{ id: "explain", label: "Insights", content: <LunaPanel key={card.id} orientation={orientation} fen={card.fen} topic={moveTopic({ san: result.answer.playedMove.san, by: card.fen.split(" ")[1] === "b" ? "b" : "w" })} /> }] : []),
    { id: "patterns", label: "Your patterns", content: <DeckPatterns stats={state.stats} /> },
    { id: "fen", label: "Position FEN", content: <section className="panel" aria-label="Card FEN"><h2>FEN</h2><p className="pgn-text">{view?.fen ?? "—"}</p></section> },
  ];
  return <BoardFrame page="train" title="Your blunder deck." label="Training position" openTab={openTab} onOpenTab={setOpenTab} tabs={tabs}
    top={strip(orientation === "w" ? "b" : "w")} bottom={strip(orientation)}
    evalBar={<EvalBar score={result ? shown?.score ?? null : null} orientation={orientation} loading={false} />}
    board={view ? <Board key={card?.id} board={(walk.view ?? view).board} turn={(walk.view ?? view).turn} {...(walk.last ? { lastMove: walk.last } : {})} orientation={orientation} legalMoves={view.legalMoves} interactive={!state.loading && !state.grading && !result} onMove={state.choose}
      highlights={badge ? [badge.square] : []} overlay={badge && <ExplainBadge spot={badge} orientation={orientation} onExplain={() => explainFromBadge(setOpenTab)} />}
      arrows={walk.away ? line ? [{ from: line.move.from, to: line.move.to }] : [] : result ? [line ? { from: line.move.from, to: line.move.to } : { from: result.answer.bestMove.from, to: result.answer.bestMove.to }] : guess ? [{ from: guess.from, to: guess.to, kind: "claim" as const }] : []} /> : <div className="board-loading">{state.loading ? "Loading position…" : "Your next position will appear here."}</div>}
    tools={<>
      <EngineHeader label="Evaluation for White" score={result ? shown?.score ?? null : null} depth={result && shown ? shown.depth : null} status={result ? walk.searching ? "playing best move…" : shown ? "after grading" : "evaluating…" : "hidden until you grade"} />
      {result && <PvLines max={engine.multipv} lines={shown?.lines ?? []} loading={!shown && (!walk.away || walk.searching)} disabled={false} onHover={() => {}} onPreview={next => setLine(current => current?.rank === next.rank ? null : next)} />}
      <EngineLineNote line={walk} />
      <div className="quiz-body"><DeckCard card={card} view={view} guess={state.guess} result={result} stats={state.stats} loading={state.loading} grading={state.grading} error={state.error}
        choose={state.choose} grade={() => void state.grade()} next={() => void state.nextCard()} explain={explain} /></div>
    </>}
    controls={<ControlBar onFlip={flip} nav={{ first: walk.start, prev: walk.prev, next: walk.next, last: walk.end, canPrev: walk.away, canNext: !!result && !walk.searching && !!(walk.view ?? view)?.legalMoves.length, canLast: walk.canLast }} menu={<>
      {card && <a href={`#/socratic?cardId=${encodeURIComponent(card.id)}`}>Practise this card with hints</a>}
      <button onClick={() => void state.nextCard()}>{result ? "Next card" : "Skip to next card"}</button>
      <button onClick={() => setOpenTab("patterns")}>Your patterns</button>
    </>} />} />;
}
