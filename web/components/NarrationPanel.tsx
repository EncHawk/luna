import { LessonText } from "./LessonText";
import { useSettingsStore } from "../state/settings";
import { useEffect, useRef, useState } from "react";
import type { Claim, NarrationEvent, NarratorMode, QuestionType } from "../../shared/types";
import { readSse } from "../api/stream";
import { SharedLevelSelect } from "./LevelSelect";
export function NarrationPanel({ fen, disabled, onHighlight, played, review, socratic, human }: { fen: string | undefined; disabled: boolean; onHighlight: (claim: Claim | null) => void; played?: { fen: string; move: string } | undefined; review?: { id: string; ply: number } | undefined; socratic?: { handleId: string } | undefined; human?: { rating: number } | undefined }) {
  const preferences = useSettingsStore(), settings = preferences.settings, level = settings.defaultLevel;
  const [text, setText] = useState(""), [claims, setClaims] = useState<Claim[]>([]);
  const [status, setStatus] = useState(""), [mode, setMode] = useState<NarratorMode | null>(null), [error, setError] = useState("");
  const [feedbackTab, setFeedbackTab] = useState("summary");
  const [claimPage, setClaimPage] = useState(0);
  const [notice, setNotice] = useState("");
  const pending = useRef<AbortController | null>(null);
  const clientId = useRef(crypto.randomUUID());
  const lastRequest = useRef<QuestionType>("why_best");
  const stop = () => { pending.current?.abort(); pending.current = null; setStatus(""); onHighlight(null); };
  useEffect(() => { stop(); setText(""); setClaims([]); setClaimPage(0); setMode(null); setError(""); setNotice(""); return stop; }, [fen, level, disabled, review?.id, review?.ply, socratic?.handleId, human?.rating]);
  useEffect(() => {
    const key = (e: KeyboardEvent) => { if (e.key === "Escape") stop(); };
    window.addEventListener("keydown", key); return () => window.removeEventListener("keydown", key);
  }, []);
  const start = async (type: QuestionType = "why_best") => {
    if (!fen || disabled || !preferences.loaded || preferences.saving) return; stop();
    lastRequest.current = type;
    const controller = new AbortController(); pending.current = controller;
    setText(""); setClaims([]); setClaimPage(0); setMode(null); setError(""); setNotice(""); setStatus("Building evidence…");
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
          if (event.data.message) setNotice(event.data.message);
        }
        if (event.event === "claims") { setClaims(event.data.claims); setStatus("Checking explanation…"); }
        if (event.event === "token") setText(previous => previous + event.data.text);
        if (event.event === "done") { setMode(event.data.mode); setText(event.data.text); setStatus(""); done = true; }
      }
      if (!done) throw new Error("Explanation stream ended before its result");
    } catch (e) { if (!controller.signal.aborted && pending.current === controller) setError(e instanceof Error ? e.message : "Explanation failed"); }
    finally { if (pending.current === controller) { pending.current = null; setStatus(""); } }
  };
  useEffect(() => { if (socratic) void start(); }, [socratic?.handleId, level, preferences.loaded, preferences.saving]);
  return <section className="panel" aria-label={human ? "Human comparison explanation" : "Position explanation"}>
    <div className="panel-heading"><h2>{human ? "Human explanation" : "Explanation"}</h2>{mode && <span className="count">{mode}</span>}</div>
    <SharedLevelSelect />
    <div className="button-row">
      <button data-explain-action={human ? undefined : ""} aria-keyshortcuts={human ? undefined : "X"} disabled={!fen || disabled || !preferences.loaded || preferences.saving} onClick={() => void start()}>{human ? "Explain human comparison" : socratic ? "Explain reveal" : review ? "Explain this move" : "Explain this position"}</button>
      {!human && !review && !socratic && <button disabled={!fen || disabled || !preferences.loaded || preferences.saving} onClick={() => void start("threat")}>What is threatened?</button>}
      {!human && !review && !socratic && played && <button disabled={disabled || !preferences.loaded || preferences.saving} onClick={() => void start("why_mistake")}>Why was my move bad?</button>}
      {status && <button onClick={stop}>Stop explanation</button>}
    </div>
    {status && <p role="status">{status}</p>}
    {notice && <p className="notice">{notice}</p>}
    {socratic && <div className="button-row" aria-label="Explanation views"><button aria-pressed={feedbackTab === "summary"} onClick={() => setFeedbackTab("summary")}>Summary</button><button aria-pressed={feedbackTab === "claims"} onClick={() => setFeedbackTab("claims")}>Verified details</button></div>}
    {text && (!socratic || feedbackTab === "summary") && (socratic ? <LessonText text={text} level={level} /> : <p className="narration-text">{text}{status && <span aria-hidden="true">▍</span>}</p>)}
    <div className="claim-chips" hidden={!!socratic && feedbackTab !== "claims"} aria-label="Verified claims">{claims.filter(c => c.status !== "dropped").slice(socratic ? claimPage : 0, socratic ? claimPage + 1 : undefined).map(claim => <button className="small" key={claim.id} onMouseEnter={() => onHighlight(claim)} onMouseLeave={event => onHighlight(document.activeElement === event.currentTarget ? claim : null)} onFocus={() => onHighlight(claim)} onBlur={() => onHighlight(null)}>{claim.status === "principle" ? "Principle" : "Verified"}: {claim.text}</button>)}</div>
    {socratic && feedbackTab === "claims" && claims.filter(c => c.status !== "dropped").length > 1 && <div className="button-row"><button disabled={claimPage === 0} onClick={() => setClaimPage(value => value - 1)}>Previous detail</button><button disabled={claimPage >= claims.filter(c => c.status !== "dropped").length - 1} onClick={() => setClaimPage(value => value + 1)}>Next detail</button></div>}
    {error && <p className="error" role="alert">{error} <button onClick={() => void start(lastRequest.current)}>Retry explanation</button></p>}
  </section>;
}
