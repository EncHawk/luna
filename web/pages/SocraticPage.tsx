import { useEffect, useState } from "react";
import { START_FEN } from "../../shared/constants";
import type { Claim, Line, SocraticStart } from "../../shared/types";
import { EvalBar } from "../components/EvalBar";
import { BoardFrame, ControlBar, EngineHeader, PlayerStrip, type FrameTab } from "../components/frame/BoardFrame";
import { NarrationPanel } from "../components/NarrationPanel";
import { PvLines } from "../components/PvLines";
import { SocraticPanel } from "../components/SocraticPanel";
import { Board } from "../components/board/Board";
import { ExplainBadge, explainFromBadge, revealBadge } from "../components/board/ExplainBadge";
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
  const [highlight, setHighlight] = useState<Claim | null>(null), [line, setLine] = useState<Line | null>(null);
  const [openTab, setOpenTab] = useState<string | null>(null);
  useEffect(() => { useSocraticStore.getState().stop(); return () => useSocraticStore.getState().stop(); }, []);
  useEffect(() => { setHighlight(null); setLine(null); }, [state.round?.handleId]);
  const revealed = state.status === "revealed" && !!state.result;
  useEffect(() => { if (!revealed && openTab === "explain") setOpenTab(null); }, [revealed, openTab]);
  const view = state.round?.position, turn = view?.turn ?? "w";
  // Oriented once per round: the side to move is at the bottom; no move flips it.
  const { orientation, flip } = useBoardOrientation("quiz", { turn });
  const ownMove = view?.legalMoves.find(m => m.uci === state.guess);
  const hintSquares = state.status === "asking" ? state.hints.flatMap(h => h.highlight) : [];
  const explain = () => explainFromBadge(setOpenTab);
  useShortcuts({ flip, explain: () => { if (revealed) explain(); } });
  const start = () => {
    const input: SocraticStart = source === "board" ? { source, fen } : source === "review" ? { source, reviewId, ...(ply ? { ply: Number(ply) } : {}) } : { source, ...(cardId ? { cardId } : {}) };
    void state.start(input);
  };
  const strip = (color: "w" | "b") => <PlayerStrip color={color} name={view && color === turn ? `You · ${color === "w" ? "White" : "Black"}` : color === "w" ? "White" : "Black"} toMove={!!view && view.turn === color}
    detail={view && color === turn ? revealed ? `${state.result!.score}/100 · ${state.result!.accepted ? "accepted" : "keep practising"}` : state.confirmed ? "Guess locked" : `Score cap ${state.hints.at(-1)?.scoreCap ?? 100}` : ""} />;
  // After the reveal the badge sits on the best move's origin square, which is highlighted too.
  const badge = revealBadge(revealed ? state.result!.bestMove : null, revealed);
  const shown = line ?? (revealed ? state.result!.lines[0] ?? null : null);
  const tabs: FrameTab[] = [
    ...(revealed && state.round ? [{ id: "explain", label: "Explanation", content: <NarrationPanel orientation={orientation} compact fen={view?.fen} disabled={false} onHighlight={setHighlight} socratic={{ handleId: state.round.handleId }} /> }] : []),
    { id: "fen", label: "Position FEN", content: <section className="panel" aria-label="Round FEN"><h2>FEN</h2><p className="pgn-text">{view?.fen ?? "Start a round to see its FEN."}</p></section> },
  ];
  return <BoardFrame page="socratic" title="Find your move." label="Socratic position" openTab={openTab} onOpenTab={setOpenTab} tabs={tabs}
    top={strip(orientation === "w" ? "b" : "w")} bottom={strip(orientation)}
    evalBar={<EvalBar score={revealed ? state.result!.lines[0]?.score ?? null : null} orientation={orientation} loading={false} />}
    board={view ? <Board key={state.round!.handleId} board={view.board} legalMoves={view.legalMoves} turn={turn} orientation={orientation}
      highlights={badge ? [...new Set([...(highlight?.squares ?? []), badge.square])] : highlight?.squares ?? hintSquares}
      overlay={badge && <ExplainBadge spot={badge} orientation={orientation} onExplain={() => explainFromBadge(setOpenTab)} />} interactive={state.status === "asking" && !state.busy && !state.confirmed} onMove={state.choose}
      arrows={highlight?.arrows.map(arrow => ({ ...arrow, kind: "claim" as const })) ?? (revealed ? [{ from: (shown?.move ?? state.result!.bestMove).from, to: (shown?.move ?? state.result!.bestMove).to }] : ownMove ? [{ from: ownMove.from, to: ownMove.to }] : [])} /> : <div className="board-loading">Start a round to see your position.</div>}
    tools={<>
      <EngineHeader label="Evaluation for White" score={revealed ? state.result!.lines[0]?.score ?? null : null} depth={revealed ? state.result!.lines[0]?.depth ?? null : null} status={revealed ? "revealed" : "hidden until you confirm"} />
      {revealed && <PvLines max={engine.multipv} lines={state.result!.lines} loading={false} disabled={false} onHover={() => {}} onPreview={next => setLine(current => current?.rank === next.rank ? null : next)} />}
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
        {revealed && <button onClick={explain}>Read the explanation</button>}
      </div>
    </>}
    controls={<ControlBar onFlip={flip} menu={<>
      {state.round && <button onClick={state.stop}>New round</button>}
      <a href="#/train">Blunder deck</a>
    </>} />} />;
}
