import { useEffect, useLayoutEffect, useRef, useState } from "react";
import { MoveText, type MoveTextProps } from "./MoveText";
import type { Level } from "../../shared/types";

/**
 * Explanation paging. Pages are built from whole sentences; a sentence is only ever split when it is
 * longer than the level's per-page maximum on its own (or contains an unbroken token such as a path).
 * The level caps are MAXIMUMS: inside a height-bounded underboard/tools panel the component measures
 * the space it has and packs as many whole sentences per page as fit, so roomy panels use fewer pages
 * and no page ever ends mid-sentence or leaves a line clipped.
 */
export const MAX_WORDS: Record<Level, number> = { beginner: 40, intermediate: 65, advanced: 110 };
export const MAX_CHARS: Record<Level, number> = { beginner: 280, intermediate: 450, advanced: 760 };

/** Split prose into sentences, keeping terminal punctuation; decimals ("−0.5"), SAN ("Nf3+") and move numbers ("17... Qg5") stay intact. */
export function lessonSentences(text: string): string[] {
  return text.trim().split(/(?<=[.!?…][)"'\]]*)(?<!(?:^|\s)\d+\.+)\s+(?=[\p{Lu}\p{N}"'(\[−+-])/u).map(s => s.trim()).filter(Boolean);
}

/** Break one over-long sentence at word boundaries (and unbroken tokens at the character cap). */
function splitLong(sentence: string, words: number, chars: number): string[] {
  const out: string[] = []; let current: string[] = [];
  const flush = () => { if (current.length) out.push(current.join(" ")); current = []; };
  for (let word of sentence.split(/\s+/).filter(Boolean)) {
    while (word.length > chars) { flush(); out.push(word.slice(0, chars)); word = word.slice(chars); }
    if (!word) continue;
    if (current.length && (current.length + 1 > words || [...current, word].join(" ").length > chars)) flush();
    current.push(word);
  }
  flush(); return out;
}

/**
 * Greedy sentence packing. `fits` (from the DOM measurement) can only make pages smaller than the
 * level maximum; a lone sentence that does not fit still gets its own page rather than being cut.
 */
export function lessonPages(text: string, level: Level, _compact = false, fits?: (page: string) => boolean): string[] {
  const words = MAX_WORDS[level], chars = MAX_CHARS[level], pages: string[] = [];
  let current = "";
  const within = (page: string) => page.split(/\s+/).length <= words && page.length <= chars && (!fits || fits(page));
  for (const sentence of lessonSentences(text)) {
    const pieces = sentence.split(/\s+/).length > words || sentence.length > chars ? splitLong(sentence, words, chars) : [sentence];
    for (const piece of pieces) {
      const candidate = current ? `${current} ${piece}` : piece;
      if (!current || within(candidate)) { current = candidate; continue; }
      pages.push(current); current = piece;
    }
  }
  if (current) pages.push(current);
  return pages;
}

const useIsoLayoutEffect = typeof window === "undefined" ? useEffect : useLayoutEffect;
const PAGER_FALLBACK = 28;

export function LessonText({ text, level, compact = false, moveRefs, activeMoveIds, onMoveHover, onMoveSpeak }: MoveTextProps & { text: string; level: Level; compact?: boolean }) {
  const root = useRef<HTMLDivElement>(null), body = useRef<HTMLDivElement>(null), pager = useRef<HTMLDivElement>(null);
  const [page, setPage] = useState(0);
  const [pages, setPages] = useState(() => lessonPages(text, level, compact));
  useIsoLayoutEffect(() => {
    const element = root.current, content = body.current;
    // Only measure where the frame bounds the height (tab panels); elsewhere the caps alone apply.
    if (!element || !content || !element.closest(".under-tab-panel")) { setPages(lessonPages(text, level, compact)); return; }
    const measure = () => {
      const width = content.clientWidth, total = element.clientHeight;
      if (!width || !total) return;
      const probe = document.createElement("p");
      probe.className = "narration-text";
      probe.style.cssText = `position:absolute;visibility:hidden;pointer-events:none;left:0;top:0;width:${width}px;margin:0;`;
      content.appendChild(probe);
      const height = (value: string) => { probe.textContent = value; return probe.scrollHeight; };
      const pagerHeight = pager.current?.offsetHeight || PAGER_FALLBACK;
      const all = lessonPages(text, level, compact, value => height(value) <= total);
      const next = all.length <= 1 ? all : lessonPages(text, level, compact, value => height(value) <= total - pagerHeight);
      probe.remove();
      setPages(current => current.length === next.length && current.every((value, index) => value === next[index]) ? current : next);
    };
    measure();
    const observer = typeof ResizeObserver === "undefined" ? null : new ResizeObserver(measure);
    observer?.observe(element);
    return () => observer?.disconnect();
  }, [text, level, compact]);
  let search = 0;
  const offsets = pages.map(value => { const offset = text.indexOf(value, search); search = Math.max(search, offset + value.length); return offset; });
  useEffect(() => {
    const ref = moveRefs?.find(ref => activeMoveIds?.includes(ref.id));
    if (!ref) return;
    const next = pages.findIndex((value, i) => offsets[i]! <= ref.start && offsets[i]! + value.length >= ref.end);
    if (next >= 0) setPage(next);
  }, [activeMoveIds, pages, text]);
  const current = Math.min(page, Math.max(0, pages.length - 1));
  return <div className="lesson-text" ref={root}>
    <div className="lesson-body" ref={body}><p className="narration-text"><MoveText text={pages[current] ?? ""} offset={offsets[current] ?? 0} moveRefs={moveRefs} activeMoveIds={activeMoveIds} onMoveHover={onMoveHover} onMoveSpeak={onMoveSpeak} /></p></div>
    {pages.length > 1 && <div className="button-row" ref={pager} aria-label="Explanation pages">
      <button disabled={current === 0} onClick={() => setPage(current - 1)}>Previous text</button><span aria-live="polite">{current + 1} / {pages.length}</span><button disabled={current === pages.length - 1} onClick={() => setPage(current + 1)}>Next text</button>
    </div>}
  </div>;
}
