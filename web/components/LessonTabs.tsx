import { useState, type ReactNode } from "react";

export function LessonTabs({ summary, explanation }: { summary: ReactNode; explanation?: ReactNode }) {
  const [tab, setTab] = useState("result");
  return <div className="lesson-tabs">
    {explanation && <div className="button-row" role="tablist" aria-label="Lesson feedback">
      {["result", "explanation"].map(name => <button key={name} id={`lesson-${name}-tab`} role="tab" aria-selected={tab === name} aria-controls={`lesson-${name}`} onClick={() => setTab(name)} onKeyDown={event => {
        if (["ArrowLeft", "ArrowRight", "Home", "End"].includes(event.key)) { event.preventDefault(); const next = event.key === "Home" ? "result" : event.key === "End" ? "explanation" : name === "result" ? "explanation" : "result"; setTab(next); document.getElementById(`lesson-${next}-tab`)?.focus(); }
      }}>{name === "result" ? "Result & hints" : "Explanation"}</button>)}
    </div>}
    <div id="lesson-result" role={explanation ? "tabpanel" : undefined} aria-labelledby={explanation ? "lesson-result-tab" : undefined} hidden={!!explanation && tab !== "result"}>{summary}</div>
    {explanation && <div id="lesson-explanation" role="tabpanel" aria-labelledby="lesson-explanation-tab" hidden={tab !== "explanation"}>{explanation}</div>}
  </div>;
}
