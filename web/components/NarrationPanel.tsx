import "./NarrationPanel.css";
import { MoveText, type MoveTextProps } from "./MoveText";
import { NarrationSpeech } from "../hooks/narrationSpeech";
import { LessonText } from "./LessonText";
import { useSettingsStore } from "../state/settings";
import { useEffect, useRef, useState } from "react";
import type { Claim, MoveRef, NarrationEvent, NarratorMode, QuestionType } from "../../shared/types";
import { readSse } from "../api/stream";
import { LevelSelect, SharedLevelSelect } from "./LevelSelect";
export function NarrationPanel({ fen, disabled, onHighlight, played, review, socratic, human, compact = false, onMoveHover, onMoveSpeak }: MoveTextProps & { fen: string | undefined; disabled: boolean; onHighlight: (claim: Claim | null) => void; played?: { fen: string; move: string } | undefined; review?: { id: string; ply: number } | undefined; socratic?: { handleId: string } | undefined; human?: { rating: number } | undefined; compact?: boolean }) {
  const preferences = useSettingsStore(), settings = preferences.settings, level = settings.defaultLevel;
  const speech = useRef<NarrationSpeech | null>(null);
  const callbacks = useRef({ onMoveSpeak }); callbacks.current = { onMoveSpeak };
  const [speaking, setSpeaking] = useState(false), [voiceAvailable, setVoiceAvailable] = useState(false), [speechError, setSpeechError] = useState("");
  const [activeMoveIds, setActiveMoveIds] = useState<string[]>([]), [moveRefs, setMoveRefs] = useState<MoveRef[]>([]);
  const [complete, setComplete] = useState(false);
  useEffect(() => {
    if (!("speechSynthesis" in window) || !("SpeechSynthesisUtterance" in window)) return;
    const synth = window.speechSynthesis;
    const voices = () => setVoiceAvailable(synth.getVoices().some(v => v.localService && v.lang.startsWith("en")));
    voices(); synth.addEventListener("voiceschanged", voices);
    speech.current = new NarrationSpeech(synth, text => new SpeechSynthesisUtterance(text), refs => {
      setActiveMoveIds(refs.map(r => r.id)); callbacks.current.onMoveSpeak?.(refs[0] ?? null);
    }, setSpeaking, () => setSpeechError("Speech is unavailable. You can still read the explanation."));
    return () => { speech.current?.stop(); speech.current = null; synth.removeEventListener("voiceschanged", voices); };
  }, []);
  const [text, setText] = useState(""), [claims, setClaims] = useState<Claim[]>([]);
  const [status, setStatus] = useState(""), [mode, setMode] = useState<NarratorMode | null>(null), [error, setError] = useState("");
  const [feedbackTab, setFeedbackTab] = useState("summary");
  const [claimPage, setClaimPage] = useState(0);
  const [notice, setNotice] = useState("");
  const pending = useRef<AbortController | null>(null);
  const clientId = useRef(crypto.randomUUID());
  const lastRequest = useRef<QuestionType>("why_best");
  const stop = () => { pending.current?.abort(); pending.current = null; setStatus(""); setComplete(true); speech.current?.stop(); onMoveHover?.(null); onHighlight(null); };
  useEffect(() => { stop(); setText(""); setMoveRefs([]); setComplete(false); setClaims([]); setClaimPage(0); setFeedbackTab("summary"); setMode(null); setError(""); setNotice(""); return stop; }, [fen, level, disabled, review?.id, review?.ply, socratic?.handleId, human?.rating]);
  useEffect(() => {
    const key = (e: KeyboardEvent) => { if (e.key === "Escape") stop(); };
    window.addEventListener("keydown", key); return () => window.removeEventListener("keydown", key);
  }, []);
  const start = async (type: QuestionType = "why_best") => {
    if (!fen || disabled || !preferences.loaded || preferences.saving || pending.current) return; stop();
    setSpeechError(""); if (settings.autoSpeak && voiceAvailable) speech.current?.start();
    if (type === "why_best" && played && !human && !review && !socratic) type = "why_mistake";
    lastRequest.current = type;
    const controller = new AbortController(); pending.current = controller;
    setText(""); setMoveRefs([]); setComplete(false); setClaims([]); setClaimPage(0); setFeedbackTab("summary"); setMode(null); setError(""); setNotice(""); setStatus("Building evidence…");
    try {
      const response = await fetch(socratic ? "/api/socratic/explain" : review ? `/api/reviews/${encodeURIComponent(review.id)}/explain` : "/api/explain", { method: "POST", headers: { "Content-Type": "application/json", "x-narration-client": clientId.current }, signal: controller.signal,
        body: JSON.stringify(socratic ? { handleId: socratic.handleId, level } : review ? { ply: review.ply, level } : { depth: settings.depth, multipv: settings.multipv, fen: type === "why_mistake" && played ? played.fen : fen, level, type: human ? "human_vs_engine" : type, ...(human ? { rating: human.rating } : {}), ...(type === "why_mistake" && played ? { move: played.move } : {}) }) });
      if (!response.ok) { const body = await response.json(); throw new Error(body.error?.message ?? "Explanation failed"); }
      let done = false;
      for await (const item of readSse(response)) {
        if (pending.current !== controller) return;
        const data = JSON.parse(item.data);
        if (item.event === "error") throw new Error(data.error?.message ?? "Explanation failed");
        const event = { event: item.event, data } as NarrationEvent;
        if (event.event === "status") {
          setStatus(event.data.message ?? (event.data.state === "loading_model" ? "Loading local model…" : event.data.state));
          if (event.data.message) { setNotice(event.data.message); if (compact) setFeedbackTab("notice"); }
        }
        if (event.event === "claims") { setClaims(event.data.claims); setStatus("Checking explanation…"); }
        if (event.event === "move_refs") setMoveRefs(event.data.moveRefs);
        if (event.event === "token") setText(previous => previous + event.data.text);
        if (event.event === "done") { setMode(event.data.mode); setText(event.data.text); setMoveRefs(event.data.moveRefs); setComplete(true); setStatus(""); done = true; }
      }
      if (!done) throw new Error("Explanation stream ended before its result");
    } catch (e) { if (!controller.signal.aborted && pending.current === controller) { speech.current?.stop(); setError(e instanceof Error ? e.message : "Explanation failed"); if (compact) setFeedbackTab("notice"); } }
    finally { if (pending.current === controller) { pending.current = null; setStatus(""); } }
  };
  useEffect(() => { speech.current?.append(text, moveRefs, complete); }, [text, moveRefs, complete]);
  useEffect(() => { if (compact && preferences.error) setFeedbackTab("notice"); }, [compact, preferences.error]);
  const visibleClaims = claims.filter(c => c.status !== "dropped"), claim = visibleClaims[claimPage];
  const unavailable = !fen || disabled || !preferences.loaded || preferences.saving;
  const action = human ? "Explain human comparison" : socratic ? "Explain reveal" : review ? "Explain this move" : "Explain this position";
  const diagnostics = [preferences.error, notice, error].filter(Boolean).join(" ");
  const secondary = !human && !review && !socratic;
  const actions = <>
    {secondary && <button disabled={unavailable} onClick={() => void start("threat")}>What is threatened?</button>}
    {secondary && played && <button disabled={unavailable} onClick={() => void start("why_mistake")}>Why was my move bad?</button>}
  </>;
  const primary = <button data-explain-action={human ? undefined : ""} aria-keyshortcuts={human ? undefined : "X"} aria-label={status ? "Stop explanation" : action} disabled={!status && unavailable} onClick={() => status ? stop() : void start()}>{compact ? status ? "Stop" : "Explain" : action}</button>;
  return <section className={compact ? "panel narration-compact" : "panel"} aria-label={human ? "Human comparison explanation" : "Position explanation"}>
    <div className="panel-heading"><h2>{human ? "Human explanation" : "Explanation"}</h2>{compact && <LevelSelect value={level} disabled={!preferences.loaded || preferences.saving} onChange={defaultLevel => void preferences.save({ defaultLevel })} />}{(mode || compact) && <span className="count" aria-label={mode ? `Source: ${mode}` : "No narration result yet"}>{mode ?? "—"}</span>}</div>
    {!compact && <SharedLevelSelect />}
    <div className="button-row narration-actions">{primary}
      <button disabled={!voiceAvailable || (!text && !status)} aria-pressed={speaking} onClick={() => {
        if (speaking) speech.current?.stop(); else { setSpeechError(""); speech.current?.start(); speech.current?.append(text, moveRefs, complete); }
      }}>{speaking ? "Stop speaking" : "Speak"}</button>
      <label className="checkbox-label"><input type="checkbox" checked={settings.autoSpeak} disabled={!preferences.loaded || preferences.saving} onChange={e => void preferences.save({ autoSpeak: e.target.checked })} />Auto-speak</label>
      {compact ? <select aria-label="Explanation view" value={feedbackTab} onChange={e => { setFeedbackTab(e.target.value); onHighlight(null); }}>
        <option value="summary">Talk it through</option><option value="claims">Verified details</option>{secondary && <option value="actions">More actions</option>}<option value="notice">{diagnostics ? "Fallback / error details" : "Status"}</option>
      </select> : <>{actions}{status && <button onClick={stop}>Stop explanation</button>}</>}
    </div>
    {(!voiceAvailable || speechError) && <p className="notice" role="status">{speechError || "No local English voice is available. You can still read the explanation."}</p>}
    {compact ? <div className="narration-content">
      {feedbackTab === "summary" && <LessonText text={text || (status ? "Working on your explanation…" : "Choose Explain to hear the verified ideas.")} level={level} compact moveRefs={moveRefs} activeMoveIds={activeMoveIds} onMoveHover={onMoveHover} onMoveSpeak={onMoveSpeak} />}
      {feedbackTab === "claims" && <div className="narration-detail" tabIndex={0} onMouseEnter={() => onHighlight(claim ?? null)} onMouseLeave={() => onHighlight(null)} onFocus={() => onHighlight(claim ?? null)} onBlur={() => onHighlight(null)} aria-label="Verified claims">
        <LessonText key={`${level}:${claim?.id}`} text={claim ? `${claim.status === "principle" ? "Principle" : "Verified"}: ${claim.text}` : "No verified details yet."} level={level} compact />
        {visibleClaims.length > 1 && <div className="button-row" aria-label="Claim pages"><button disabled={claimPage === 0} onClick={() => setClaimPage(value => value - 1)}>Previous detail</button><span>{claimPage + 1} / {visibleClaims.length}</span><button disabled={claimPage >= visibleClaims.length - 1} onClick={() => setClaimPage(value => value + 1)}>Next detail</button></div>}
      </div>}
      {feedbackTab === "actions" && <div className="button-row">{actions}</div>}
      {feedbackTab === "notice" && <><LessonText key={diagnostics} text={diagnostics || status || "No runtime warnings."} level={level} compact />{error && <button disabled={unavailable} onClick={() => void start(lastRequest.current)}>Retry explanation</button>}</>}
    </div> : <>
      {status && <p role="status">{status}</p>}
      {notice && <p className="notice">{notice}</p>}
      {text && <p className="narration-text"><MoveText text={text} moveRefs={moveRefs} activeMoveIds={activeMoveIds} onMoveHover={onMoveHover} />{status && <span aria-hidden="true">▍</span>}</p>}
      <div className="claim-chips" aria-label="Verified claims">{visibleClaims.map(claim => <button className="small" key={claim.id} onMouseEnter={() => onHighlight(claim)} onMouseLeave={event => onHighlight(document.activeElement === event.currentTarget ? claim : null)} onFocus={() => onHighlight(claim)} onBlur={() => onHighlight(null)}>{claim.status === "principle" ? "Principle" : "Verified"}: {claim.text}</button>)}</div>
      {error && <p className="error" role="alert">{error} <button onClick={() => void start(lastRequest.current)}>Retry explanation</button></p>}
    </>}
  </section>;
}
