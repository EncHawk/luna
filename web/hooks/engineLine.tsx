import { useEffect } from "react";
import { formatMoves } from "../components/frame/BoardFrame";
import { recallAnalysis, type KnownAnalysis } from "../state/analysisMemory";
import { exploreLastMove, explorePlayed, useExploreStore } from "../state/explore";
import { lineEntries } from "../../shared/move-tree";

/**
 * Stockfish's own line from one position, walked with the arrows: forward plays its best move for whichever side is to
 * move, back retraces. Nothing is saved, and leaving the position discards it. Pass null while the answer must stay hidden.
 */
export function useEngineLine(from: { id: string; fen: string; best?: string | undefined; known?: KnownAnalysis | null | undefined } | null) {
  const x = useExploreStore(), key = from ? `${from.id} ${from.fen}` : "";
  useEffect(() => () => useExploreStore.getState().exit(), [key]);
  const active = !!from && x.active && x.gameId === key, away = active && x.cursor > 0, store = useExploreStore.getState;
  return {
    /** The board is on one of the engine's moves, not on the position itself. */
    away, searching: !!from && x.searching, loading: x.loading, error: from ? x.error : null,
    view: away ? x.view : null, last: away ? exploreLastMove(x) : undefined, analysis: away && x.view ? recallAnalysis(x.view.fen) : null,
    /** The last move with the position it was played from, for Luna. */
    played: away ? explorePlayed(x, 1)[0] : undefined,
    moves: away ? formatMoves(x.initialFen, lineEntries(x.tree, x.line.slice(0, x.cursor)).map(entry => entry.san)) : "",
    canLast: active && x.cursor < x.line.length,
    next: () => { if (from) void store().forward({ game: { id: key, initialFen: from.fen, plies: [] }, ply: 0, best: from.best, known: from.known }); },
    prev: () => { if (away) void store().step(-1); else store().exit(); },
    start: () => { if (away) void store().goTo(0); else store().exit(); },
    end: () => { if (active) void store().goTo(store().line.length); },
    play: (uci: string) => { void store().play(uci); },
    exit: () => store().exit(),
  };
}
export type EngineLine = ReturnType<typeof useEngineLine>;

export function EngineLineNote({ line }: { line: EngineLine }) {
  return <>
    {(line.away || line.searching) && <div className="explore-note tools-note" role="status">
      <span>{line.searching ? "Finding Stockfish's best move…" : "Stockfish's line, not saved"}{line.moves && <> · <strong>{line.moves}</strong></>}</span>
      <button type="button" className="small" onClick={line.exit}>Back to position</button></div>}
    {line.error && <p className="error tools-note" role="alert">{line.error}</p>}
  </>;
}
