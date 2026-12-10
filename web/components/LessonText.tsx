import { useState } from "react";
import type { Level } from "../../shared/types";

// Keep each teaching view short; paging retains every word without a scroll pane.
export function lessonPages(text: string, level: Level): string[] {
  const size = { beginner: 30, intermediate: 45, advanced: 60 }[level];
  const words = text.trim().split(/\s+/).filter(Boolean), pages = [];
  for (let i = 0; i < words.length; i += size) pages.push(words.slice(i, i + size).join(" "));
  return pages;
}
export function LessonText({ text, level }: { text: string; level: Level }) {
  const [page, setPage] = useState(0), pages = lessonPages(text, level), current = Math.min(page, Math.max(0, pages.length - 1));
  return <div className="lesson-text"><p className="narration-text">{pages[current]}</p>{pages.length > 1 && <div className="button-row" aria-label="Explanation pages">
    <button disabled={current === 0} onClick={() => setPage(current - 1)}>Previous text</button><span aria-live="polite">{current + 1} / {pages.length}</span><button disabled={current === pages.length - 1} onClick={() => setPage(current + 1)}>Next text</button>
  </div>}</div>;
}
