import { SharedLevelSelect } from "./LevelSelect";
import { useState } from "react";
import { useSettingsStore } from "../state/settings";
import { LessonText } from "./LessonText";
import { SOCRATIC_SCORE_CAPS } from "../../shared/constants";
import type { SocraticState } from "../state/socratic";
export function SocraticPanel({ state }: { state: SocraticState }) {
  const level = useSettingsStore(s => s.settings.defaultLevel);
  const [hintPage, setHintPage] = useState<number | null>(null);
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
      <div className="button-row">{["Theme", "Piece", "Destination file"].map((label, index) => <button key={label} disabled={confirmed || !!busy || (hints.at(-1)?.level ?? 0) !== index} onClick={() => { setHintPage(null); void state.hint(); }}>Hint {index + 1}: {label} · cap {SOCRATIC_SCORE_CAPS[index + 1]}</button>)}</div>
      {hints.length > 0 && <div aria-label="Hints"><div className="button-row">{hints.map((hint, index) => <button key={hint.level} aria-pressed={(hintPage ?? hints.length - 1) === index} onClick={() => setHintPage(index)}>Read hint {hint.level}</button>)}</div>
        <LessonText compact key={hintPage ?? hints.length - 1} text={hints[Math.min(hintPage ?? hints.length - 1, hints.length - 1)]!.text} level={level} /></div>}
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
      <div className="lesson-pv" tabIndex={0}>Best line: {result.lines[0]?.pvSan.slice(0, 8).join(" ")}</div>
    </div>}
    {error && <p role="alert" className="error">{error}</p>}
    {round && <button className="small" onClick={state.stop}>New round</button>}
  </section>;
}
