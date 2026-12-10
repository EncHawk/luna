import { SharedLevelSelect } from "./LevelSelect";
import { SOCRATIC_SCORE_CAPS } from "../../shared/constants";
import type { SocraticState } from "../state/socratic";
export function SocraticPanel({ state }: { state: SocraticState }) {
  const { status, round, hints, guess, result, busy, error, confirmed } = state;
  const move = round?.position.legalMoves.find(m => m.uci === guess);
  const cap = hints.at(-1)?.scoreCap ?? 100;
  return <section className="panel" aria-label="Socratic round">
    <div className="panel-heading"><h2>{status === "revealed" ? "Your result" : "Find your move"}</h2><span className="count">{status === "revealed" ? "Revealed" : `Score cap ${cap}`}</span></div>
    {status !== "revealed" && <SharedLevelSelect />}
    {status === "idle" && <p>Start a round. The engine's answer stays hidden until you confirm a legal move.</p>}
    {status === "loading" && <p role="status">Preparing your position…</p>}
    {status === "asking" && <>
      <p>Choose a move on the board, then confirm it. Your confirmed guess is locked.</p>
      <div className="button-row">{["Theme", "Piece", "Destination file"].map((label, index) => <button key={label} disabled={confirmed || !!busy || (hints.at(-1)?.level ?? 0) !== index} onClick={() => void state.hint()}>Hint {index + 1}: {label} · cap {SOCRATIC_SCORE_CAPS[index + 1]}</button>)}</div>
      <ol aria-label="Hints">{hints.map(hint => <li key={hint.level}><p>{hint.text} <span className="count">{hint.claims[0]?.status === "principle" ? "Principle" : "Verified"} · cap {hint.scoreCap}</span></p></li>)}</ol>
      <label htmlFor="socratic-move">Your move <select id="socratic-move" value={guess ?? ""} disabled={confirmed || !!busy} onChange={e => state.choose(e.target.value)}><option value="" disabled>Choose legal SAN</option>{round?.position.legalMoves.map(m => <option key={m.uci} value={m.uci}>{m.san}</option>)}</select></label>
      <p aria-live="polite">{move ? `Your choice: ${move.san}` : "No move selected."}</p>
      <button className="primary" disabled={!guess || !!busy} onClick={() => void state.confirm()}>{confirmed ? "Retry scoring" : "Confirm"} {move?.san ?? "guess"}</button>
      {busy && <p role="status">{busy === "hint" ? "Checking your next hint…" : "Scoring your confirmed move…"}</p>}
    </>}
    {status === "revealed" && result && <div aria-live="polite">
      <p><strong>{result.accepted ? "Accepted" : "Keep practising"} · {result.score}/100</strong></p>
      <p>{result.move.san} · {result.rank ? `Rank ${result.rank}` : "Outside the top 5"} · {result.classification.replaceAll("_", " ")}</p>
      <p>{result.loss.toFixed(1)} expected-score points lost · {result.hintsUsed} hints · cap {result.scoreCap}</p>
      <p>Best move: <strong>{result.bestMove.san}</strong></p>
      <p>Best line: {result.lines[0]?.pvSan.slice(0, 8).join(" ")}</p>
    </div>}
    {error && <p role="alert" className="error">{error}</p>}
    {round && <button className="small" onClick={state.stop}>New round</button>}
  </section>;
}
