import { LunaPanel } from "./LunaPanel";
import { humanTopic } from "./lunaTopics";
import { useEffect } from "react";
import type { Color, Health, HumanLike, Line } from "../../shared/types";
import { useSettingsStore } from "../state/settings";
import { useHumanStore } from "../state/humanlike";

export function HumanComparison({ data, best }: { data: HumanLike; best: Line | undefined }) {
  const first = data.engineBest ?? best?.move;
  return <>
    <p className="muted">{first ? `Engine first choice: ${first.san}${data.depth ? ` (depth ${data.depth})` : ""}` : "Engine line unavailable"}. Probabilities describe Maia’s learned move preferences, not winning chances.</p>
    <ol className="human-moves" aria-label="Human move probabilities">{data.moves.map(move => <li key={move.uci}>
      <span><strong>{move.san}</strong>{move.uci === first?.uci ? " · engine first choice" : ""}</span><span>{move.prob.toFixed(2)}%</span>
      <meter min={0} max={100} value={move.prob} aria-label={`${move.san} probability`} />
    </li>)}</ol>
    {!data.moves.length && <p>No legal moves in this position.</p>}
    <div className="human-flags" aria-label="Human comparison flags">
      {data.flags.includes("hard_to_find") && <p>Hard to find: the engine’s best move has under 10% Maia probability at this rating.</p>}
      {data.flags.includes("popular_mistake") && <p>Popular mistake: Maia’s most likely move loses at least 10 expected-score percentage points for the mover.</p>}
    </div>
  </>;
}
export function HumanVsEngine({ maia, fen, lines, disabled, paused = false, orientation = "w", lastMove }: { maia: Health["maia"] | undefined; fen: string | undefined; lines: Line[]; disabled: boolean; paused?: boolean; orientation?: Color; lastMove?: { fenBefore: string; uci: string } | undefined }) {
  const state = useHumanStore(), preferences = useSettingsStore();
  const preferred = preferences.settings.humanRating;
  const rating = maia?.ratings.includes(preferred) ? preferred : maia?.ratings[0];
  useEffect(() => {
    if (maia?.available && fen && rating && !disabled && !paused) void useHumanStore.getState().load(fen, rating);
    else useHumanStore.getState().cancel();
    return () => useHumanStore.getState().cancel();
  }, [maia?.available, fen, rating, disabled, paused]);
  if (!maia?.available) return null;
  const current = state.fen === fen && state.data?.rating === rating ? state.data : null;
  return <><section className="panel" aria-label="Human versus engine">
    <div className="panel-heading"><h2>Human versus engine</h2><span className="count">Maia</span></div>
    <label htmlFor="human-rating">Human rating</label><select id="human-rating" value={rating} disabled={!fen || disabled || preferences.saving} onChange={e => void preferences.save({ humanRating: Number(e.target.value) })}>{maia.ratings.map(value => <option key={value} value={value}>{value}</option>)}</select>
    {rating !== preferred && <p role="status">Saved rating {preferred} is not installed; showing {rating}. Choose a rating to save a new default.</p>}
    {preferences.error && <p role="alert" className="error">{preferences.error}</p>}
    {paused && <p role="status">Automatic comparison paused. Press E on Analyze to resume.</p>}
    {state.loading && <p role="status">Comparing human preferences…</p>}
    {current && <HumanComparison data={current} best={lines[0]} />}
    {state.error && <p className="error" role="alert">{state.error} <button disabled={!fen || disabled || paused || !rating} onClick={() => { if (fen && rating) void state.load(fen, rating); }}>Retry comparison</button></p>}
    {disabled && <p className="muted">Return to the main position to compare moves.</p>}
  </section>{current?.moves[0] && <LunaPanel fen={fen} lastMove={lastMove} orientation={orientation} disabled={disabled || paused}
    topic={humanTopic(current.moves[0].san, current.moves[0].uci === (current.engineBest ?? lines[0]?.move)?.uci)} />}</>;
}
