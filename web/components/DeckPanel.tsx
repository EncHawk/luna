import { SharedLevelSelect } from "./LevelSelect";
import { useSettingsStore } from "../state/settings";
import { LessonText } from "./LessonText";
import type { Card, CardGradeResult, DeckStats, PositionView } from "../../shared/types";

/** The card quiz: withholds the answer, tags and schedule until the move is graded. */
export function DeckCard({ card, view, guess, result, stats, loading, grading, error, choose, grade, next, explain }: {
  card: Card | null; view: PositionView | null; guess: string | null; result: CardGradeResult | null;
  stats: DeckStats | null; loading: boolean; grading: boolean; error: string | null;
  choose(move: string): void; grade(): void; next(): void; explain?: () => void;
}) {
  const level = useSettingsStore(s => s.settings.defaultLevel);
  return <section className="panel" aria-label="Blunder deck"><div className="panel-heading"><h2>{result ? result.correct ? "Correct" : "Try this idea next time" : "Find the best move"}</h2><span className="count">{stats?.due ?? "—"} due</span></div>
    {!result && <SharedLevelSelect />}
    {loading ? <p role="status">Loading cards…</p> : !card ? <p role="status">No cards due. Make cards from a completed game review, or return when your next review is due.</p> : <>
      {!result && <p>{view?.turn === "w" ? "White" : "Black"} to move. Choose on the board or in the move list, then grade your answer.</p>}
      {!result ? <form onSubmit={event => { event.preventDefault(); grade(); }}>
        <label htmlFor="deck-move">Your move</label><select id="deck-move" value={guess ?? ""} disabled={!view || grading} onChange={event => choose(event.target.value)}>
          <option value="" disabled>Choose a move</option>{view?.legalMoves.map(move => <option key={move.uci} value={move.uci}>{move.san} ({move.uci})</option>)}
        </select><div className="button-row"><button className="primary" disabled={!guess || !view || grading}>{grading ? "Grading…" : "Grade answer"}</button></div>
      </form> : <div role="status" className="deck-result">
        <p>Best move: <strong>{result.answer.bestMove.san}</strong> · Accepted: {result.answer.accepted.map(m => m.san).join(", ")}</p>
        <LessonText compact level={level} text={`In your game: ${result.answer.playedMove.san}. ${result.correct ? "You recalled an accepted move." : `Compare your move with ${result.answer.bestMove.san} and replay the position before the next attempt.`}`} /><p>Theme: {card.tags.map(tag => tag.replaceAll("_", " ")).join(", ")} · {card.phase}</p>
        <p>Next due: <time dateTime={new Date(result.schedule.dueAt).toISOString()}>{new Date(result.schedule.dueAt).toLocaleString()}</time> · {result.schedule.intervalDays} day(s)</p>
        <div className="button-row"><button className="primary" onClick={next}>Next card</button>{explain && <button onClick={explain}>Read the explanation</button>}</div>
      </div>}
    </>}
    {error && <p className="error" role="alert">{error} <button onClick={next}>Refresh deck</button></p>}
  </section>;
}

export function DeckPatterns({ stats }: { stats: DeckStats | null }) {
  if (!stats) return <p>Loading your patterns…</p>;
  return <section className="panel deck-patterns" aria-label="Mistake themes"><div className="under-columns">
    <div><h2>Your recurring pattern</h2><p>{stats.recurringPattern?.replaceAll("_", " ") ?? "No patterns yet"}</p><p>{stats.total} cards · {stats.newRemaining} new cards remaining today</p></div>
    <div><h3>Mistakes by theme</h3><div className="deck-stats">{Object.entries(stats.byTag).map(([tag, count]) => <div key={tag}><span>{tag.replaceAll("_", " ")}</span><meter min={0} max={Math.max(1, stats.total)} value={count} aria-label={tag.replaceAll("_", " ")} /><strong>{count}</strong></div>)}</div></div>
    <div><h3>Mistakes by phase</h3><div className="deck-stats">{Object.entries(stats.byPhase).map(([phase, count]) => <div key={phase}><span>{phase}</span><meter min={0} max={Math.max(1, stats.total)} value={count} aria-label={phase} /><strong>{count}</strong></div>)}</div></div>
  </div></section>;
}
