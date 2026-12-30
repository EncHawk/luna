import { useEffect, useState } from "react";
import { START_FEN } from "../../shared/constants";
import type { Line, SocraticStart } from "../../shared/types";
import { EvalBar } from "../components/EvalBar";
import { BoardFrame, ControlBar, EngineHeader, PlayerStrip, type FrameTab } from "../components/frame/BoardFrame";
import { LunaPanel } from "../components/LunaPanel";
import { moveTopic } from "../components/lunaTopics";
import { PvLines } from "../components/PvLines";
import { SocraticPanel } from "../components/SocraticPanel";
import { Board } from "../components/board/Board";
import { ExplainBadge, explainFromBadge, revealBadge } from "../components/board/ExplainBadge";
import { EngineLineNote, useEngineLine } from "../hooks/engineLine";
import { useShortcuts } from "../hooks/shortcuts";
import { useEnginePrefs } from "../state/enginePrefs";
import { useBoardOrientation } from "../state/orientation";
import { useSocraticStore } from "../state/socratic";
import { useStore } from "../state/store";

export function SocraticPage({ query = "" }: { query?: string }) {
  const params = new URLSearchParams(query), state = useSocraticStore(), engine = useEnginePrefs();
  const [source, setSource] = useState<SocraticStart["source"]>(params.has("reviewId") ? "review" : params.has("cardId") ? "card" : "board");
  const [fen, setFen] = useState(params.get("fen") ?? useStore.getState().view?.fen ?? START_FEN);
  const [reviewId, setReviewId] = useState(params.get("reviewId") ?? ""), [ply, setPly] = useState(params.get("ply") ?? "");
  const [cardId, setCardId] = useState(params.get("cardId") ?? "");
  const [line, setLine] = useState<Line | null>(null);
  const [openTab, setOpenTab] = useState<string | null>(null);
  useEffect(() => { useSocraticStore.getState().stop(); return () => useSocraticStore.getState().stop(); }, []);
  useEffect(() => { setLine(null); }, [state.round?.handleId]);
  const revealed = state.status === "revealed" && !!state.result;
  useEffect(() => { if (!revealed && openTab === "explain") setOpenTab(null); }, [revealed, openTab]);
  const view = state.round?.position, turn = view?.turn ?? "w";
  // Oriented once per round: the side to move is at the bottom; no move flips it.
  const { orientation, flip } = useBoardOrientation("quiz", { turn });
  const ownMove = view?.legalMoves.find(m => m.uci === state.guess);
  const hintSquares = state.status === "asking" ? state.hints.flatMap(h => h.highlight) : [];
  const explain = () => explainFromBadge(setOpenTab);
  // After the reveal the arrows walk Stockfish's line; before it they do nothing, so nothing leaks.
  const top = state.result?.lines[0];
  const walk = useEngineLine(revealed && view ? { id: state.round!.handleId, fen: view.fen, best: state.result!.bestMove.uci, known: top && { lines: state.result!.lines, depth: top.depth, score: top.score, multipv: state.result!.lines.length } } : null);
  useEffect(() => { setLine(null); }, [walk.view?.fen]);
  useShortcuts({ flip, explain: () => { if (revealed) explain(); }, previous: walk.prev, next: walk.next, start: walk.start, end: walk.end, escape: walk.exit });
  const start = () => {
    const input: SocraticStart = source === "board" ? { source, fen } : source === "review" ? { source, reviewId, ...(ply ? { ply: Number(ply) } : {}) } : { source, ...(cardId ? { cardId } : {}) };
    void state.start(input);
  };
  const strip = (color: "w" | "b") => <PlayerStrip color={color} name={view && color === turn ? `You · ${color === "w" ? "White" : "Black"}` : color === "w" ? "White" : "Black"} toMove={!!view && (walk.view ?? view).turn === color}
    detail={view && color === turn ? revealed ? `${state.result!.score}/100 · ${state.result!.accepted ? "accepted" : "keep practising"}` : state.confirmed ? "Guess locked" : `Score cap ${state.hints.at(-1)?.scoreCap ?? 100}` : ""} />;
  // After the reveal the badge sits on the best move's origin square, which is highlighted too.
  const badge = revealBadge(revealed ? state.result!.bestMove : null, revealed && !walk.away);
  const shown = line ?? (revealed ? state.result!.lines[0] ?? null : null);
  const lines = walk.away ? walk.analysis?.lines ?? [] : revealed ? state.result!.lines : [], score = (walk.away ? walk.analysis : lines[0])?.score ?? null;
  const tabs: FrameTab[] = [
    ...(revealed && state.round ? [{ id: "explain", label: "Insights", content: <LunaPanel key={state.round.handleId} orientation={orientation} fen={view?.fen} topic={moveTopic({ san: state.result!.move.san, by: view?.turn ?? "w", verdict: state.result!.classification })} /> }] : []),
    { id: "fen", label: "Position FEN", content: <section className="panel" aria-label="Round FEN"><h2>FEN</h2><p className="pgn-text">{view?.fen ?? "Start a round to see its FEN."}</p></section> },
  ];
  return <BoardFrame page="socratic" title="Find your move." label="Socratic position" openTab={openTab} onOpenTab={setOpenTab} tabs={tabs}
    top={strip(orientation === "w" ? "b" : "w")} bottom={strip(orientation)}
    evalBar={<EvalBar score={score} orientation={orientation} loading={false} />}
    board={view ? <Board key={state.round!.handleId} board={(walk.view ?? view).board} legalMoves={view.legalMoves} turn={(walk.view ?? view).turn} {...(walk.last ? { lastMove: walk.last } : {})} orientation={orientation}
      highlights={badge ? [badge.square] : hintSquares}
      overlay={badge && <ExplainBadge spot={badge} orientation={orientation} onExplain={() => explainFromBadge(setOpenTab)} />} interactive={state.status === "asking" && !state.busy && !state.confirmed} onMove={state.choose}
      arrows={walk.away ? line ? [{ from: line.move.from, to: line.move.to }] : [] : revealed ? [{ from: (shown?.move ?? state.result!.bestMove).from, to: (shown?.move ?? state.result!.bestMove).to }] : ownMove ? [{ from: ownMove.from, to: ownMove.to }] : []} /> : <div className="board-loading">Start a round to see your position.</div>}
    tools={<>
      <EngineHeader label="Evaluation for White" score={score} depth={lines[0]?.depth ?? null} status={walk.searching ? "playing best move…" : revealed ? "revealed" : "hidden until you confirm"} />
      {revealed && <PvLines max={engine.multipv} lines={lines} loading={walk.searching} disabled={false} onHover={() => {}} onPreview={next => setLine(current => current?.rank === next.rank ? null : next)} />}
      <EngineLineNote line={walk} />
      <div className="quiz-body">
        {state.status === "idle" && <section className="panel" aria-label="Socratic source"><h2>Choose a position</h2>
          <form onSubmit={e => { e.preventDefault(); start(); }}>
            <label>Position source <select value={source} onChange={e => setSource(e.target.value as SocraticStart["source"])}><option value="board">Current board / FEN</option><option value="review">Review mistake</option><option value="card">Due card</option></select></label>
            {source === "board" && <label>Canonical FEN<textarea value={fen} onChange={e => setFen(e.target.value)} required /></label>}
            {source === "review" && <><label>Review ID<input value={reviewId} onChange={e => setReviewId(e.target.value)} required /></label><label>Ply (optional)<input type="number" min="1" step="1" value={ply} onChange={e => setPly(e.target.value)} /></label><p>Without a ply, practise the reviewed mistake with the largest loss.</p></>}
            {source === "card" && <><label>Due card ID (optional)<input value={cardId} onChange={e => setCardId(e.target.value)} /></label><p>Practice leaves the card's deck schedule unchanged.</p></>}
            <button className="primary">Start round</button>
          </form>
        </section>}
        <SocraticPanel state={state} />
        {revealed && <button onClick={explain}>Ask Luna about it</button>}
      </div>
    </>}
    controls={<ControlBar onFlip={flip} nav={{ first: walk.start, prev: walk.prev, next: walk.next, last: walk.end, canPrev: walk.away, canNext: revealed && !walk.searching && !!(walk.view ?? view)?.legalMoves.length, canLast: walk.canLast }} menu={<>
      {state.round && <button onClick={state.stop}>New round</button>}
      <a href="#/train">Blunder deck</a>
    </>} />} />;
}
