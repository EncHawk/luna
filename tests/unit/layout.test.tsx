import { expect, test } from "bun:test";
import { readFileSync } from "node:fs";
import { renderToStaticMarkup } from "react-dom/server";
import { lessonPages, LessonText } from "../../web/components/LessonText";
import { keepCurrentMoveVisible } from "../../web/hooks/currentMove";
import { EvalBar } from "../../web/components/EvalBar";
const css = readFileSync(new URL("../../web/styles/layout.css", import.meta.url), "utf8");
test("viewport, board and explicit scroll-container contracts", () => {
  expect(css).toMatch(/html, body\s*\{[^}]*overflow: hidden/);
  expect(css).toMatch(/#root\s*\{[^}]*height: 100dvh[^}]*overflow: hidden/);
  expect(css).toMatch(/main\s*\{[^}]*min-height: 0[^}]*overflow: hidden/);
  expect(css).toContain("width: min(calc(100cqw - 40px), 100cqh)");
  expect(css).toMatch(/\.review-moves, \.move-history, \.pv-lines, \.human-moves\s*\{[^}]*position: relative[^}]*max-height:[^}]*overflow: auto/);
  expect(css).toMatch(/\.learning-page aside\s*\{[^}]*overflow: hidden/);
  expect(css).toMatch(/\.review-page aside\s*\{[^}]*overflow: hidden/);
  expect(css).toMatch(/\.review-page \.moves-panel\s*\{[^}]*flex: 1[^}]*min-height: 0/);
  expect(css).toMatch(/\.review-page \.review-moves\s*\{[^}]*flex: 1[^}]*max-height: none/);
  expect(css).toMatch(/\.workspace \.panel\.narration-compact\s*\{[^}]*height: 240px/);
  expect(css).toMatch(/\.settings-content\s*\{[^}]*overflow: auto/);
  // Analyze: tabbed side column; only the move list, engine lines and the reading tabs scroll.
  expect(css).toMatch(/\.analyze-page aside\.analyze-side\s*\{[^}]*display: flex[^}]*overflow: hidden/);
  expect(css).toMatch(/\.analyze-main\s*\{[^}]*overflow: hidden/);
  expect(css).toMatch(/\.analyze-main \.analyze-moves\s*\{[^}]*flex: 1 1 auto[^}]*min-height: 0/);
  expect(css).toMatch(/\.analyze-moves \.move-history\s*\{[^}]*flex: 1 1 auto[^}]*min-height: 0[^}]*max-height: none/);
  expect(css).toMatch(/\.analyze-scroll\s*\{[^}]*overflow: auto/);
});
test("Analyze composes engine lines and moves in one tab; reading and tools live in their own tabs", () => {
  const app = readFileSync(new URL("../../web/App.tsx", import.meta.url), "utf8");
  const main = app.indexOf('id="analyze-moves"'), explain = app.indexOf('id="analyze-explain"'), tools = app.indexOf('id="analyze-tools"');
  expect(main).toBeGreaterThan(0); expect(explain).toBeGreaterThan(main); expect(tools).toBeGreaterThan(explain);
  const section = (from: number, to: number) => app.slice(from, to);
  expect(section(main, explain)).toContain('aria-label="Engine analysis"'); expect(section(main, explain)).toContain('className="move-history"');
  expect(section(explain, tools)).toContain("<NarrationPanel"); expect(section(tools, app.indexOf("</aside>"))).toContain("<FenInput />");
});
test("lesson pages bound each explanation level and retain the complete text", () => {
  const text = Array.from({ length: 220 }, (_, i) => `word${i}`).join(" ");
  for (const [level, size] of [["beginner", 30], ["intermediate", 45], ["advanced", 60]] as const) {
    const pages = lessonPages(text, level);
    expect(pages.every(page => page.split(" ").length <= size)).toBe(true);
    expect(pages.join(" ")).toBe(text);
    const html = renderToStaticMarkup(<LessonText text={text} level={level} />);
    expect(html).toContain("Next text"); expect(html).not.toContain("word219");
  }
});
test("current move scroll changes only its own container, in both directions", () => {
  let rect = { top: 260, bottom: 304 };
  const container = { scrollTop: 40, getBoundingClientRect: () => ({ top: 100, bottom: 250 }), querySelector: () => ({ getBoundingClientRect: () => rect }) };
  keepCurrentMoveVisible(container as unknown as HTMLElement); expect(container.scrollTop).toBe(94);
  rect = { top: 60, bottom: 104 }; keepCurrentMoveVisible(container as unknown as HTMLElement); expect(container.scrollTop).toBe(54);
  rect = { top: 110, bottom: 154 }; keepCurrentMoveVisible(container as unknown as HTMLElement); expect(container.scrollTop).toBe(54);
});
test("unknown and withheld evaluations render a neutral bar", () => {
  const html = renderToStaticMarkup(<EvalBar score={null} orientation="w" loading={false} />);
  expect(html).toContain('aria-valuenow="50"'); expect(html).toContain("—");
});
