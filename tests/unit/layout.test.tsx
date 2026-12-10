import { expect, test } from "bun:test";
import { readFileSync } from "node:fs";
import { renderToStaticMarkup } from "react-dom/server";
import { lessonPages, LessonText } from "../../web/components/LessonText";
import { keepCurrentMoveVisible } from "../../web/hooks/currentMove";
import { EvalBar } from "../../web/components/EvalBar";
import { cellsFrom, formatMoves, MoveTable, UnderTabs } from "../../web/components/frame/BoardFrame";
import { START_FEN } from "../../shared/constants";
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
});
const frame = readFileSync(new URL("../../web/styles/frame.css", import.meta.url), "utf8");
test("board frame: height-bound board, tabs inside the tools column, narrow fallback under the board", () => {
  expect(frame).toMatch(/\.frame-host\s*\{[^}]*min-height: 0[^}]*container: frame \/ size/);
  // Wide: the board edge is bound by the container HEIGHT (minus two strips), width only as a backstop.
  expect(frame).toMatch(/\.frame\s*\{[^}]*--board: max\(200px, min\(100cqh - 2 \* var\(--strip\)[^;]*100cqw - 360px[^}]*height: 100cqh/);
  expect(frame).toMatch(/--tools-w: clamp\(360px, 100cqw - var\(--board\)[^;]*, 440px\)/);
  expect(frame).toMatch(/\.frame\s*\{[^}]*justify-content: center/);
  expect(frame).toMatch(/\.frame:has\(\.board-shell\.coords-outside\)\s*\{\s*--coord-l: 16px; --coord-b: 18px;/);
  // Slim eval bar = board height, number pinned to the bottom.
  expect(frame).toMatch(/\.frame-stage \.eval-bar\s*\{[^}]*height: var\(--board\)/);
  expect(frame).toMatch(/\.frame-stage \.eval-label, \.frame-stage \.eval-bar\.flipped \.eval-label\s*\{[^}]*top: auto; bottom: 2px/);
  // Tools column: body (move list) keeps >= 30% and shares the height with the open panel.
  expect(frame).toMatch(/\.frame-tools-body\s*\{[^}]*min-height: 30%[^}]*overflow: hidden/);
  expect(frame).toMatch(/\.frame\.tab-open \.frame-tools-body\s*\{\s*flex: 1 1 0;/);
  expect(frame).toMatch(/\.frame\.tab-open \.under-tabs\s*\{\s*flex: 1 1 0;/);
  expect(frame).toMatch(/\.under-tab-panel\s*\{[^}]*flex: 1 1 0; min-height: 0[^}]*overflow: auto/);
  expect(frame).toMatch(/\.move-table-scroll\s*\{[^}]*flex: 1 1 auto[^}]*min-height: 0[^}]*overflow: auto/);
  expect(frame).toMatch(/\.frame-menu-list\s*\{[^}]*position: absolute[^}]*bottom: calc\(100% \+ 6px\)/);
  // Narrow fallback: tabs under board + tools; an open panel has a fixed height and shrinks the board.
  const narrow = frame.slice(frame.indexOf("@container frame (max-width: 879px)"));
  expect(narrow.length).toBeGreaterThan(40);
  expect(narrow).toMatch(/100cqh - var\(--tabbar\) - var\(--panel-h\)/);
  expect(narrow).toMatch(/grid-template-areas: "board body" "board controls" "tabs tabs"/);
  expect(narrow).toMatch(/\.frame\.tab-open\s*\{\s*--panel-h: clamp\(/);
  expect(narrow).toMatch(/\.under-tab-panel\s*\{[^}]*height: var\(--panel-h\)/);
  const source = readFileSync(new URL("../../web/components/frame/BoardFrame.tsx", import.meta.url), "utf8");
  expect(source).toMatch(/<section className="frame-tools"[^]*?<div className="frame-tools-body">[^]*?<UnderTabs[^]*?<div className="frame-controls">[^]*?<\/section>/);
});
test("move table pairs White and Black per row and interrupts the row for a comment", () => {
  const cells = cellsFrom(START_FEN, ["e4", "e5", "Nf3"]).map((cell, index) => index === 0 ? { ...cell, glyph: "?", comment: "Mistake. Best was d4." } : cell);
  const html = renderToStaticMarkup(<MoveTable label="Moves" moves={cells} selectedPly={2} onSelect={() => {}} />);
  expect(html).toContain("<th scope=\"row\">1</th>"); expect(html).toContain("e4?"); expect(html).toContain("Mistake. Best was d4.");
  expect(html.indexOf("Mistake. Best was d4.")).toBeLessThan(html.indexOf(">e5<")); expect(html).toMatch(/aria-current="step"[^>]*>e5/);
  const black = cellsFrom("4k3/8/8/8/8/8/8/4K3 b - - 0 12", ["Kd7", "Kd2"]);
  expect(black[0]).toMatchObject({ color: "b", fullmove: 12 }); expect(black[1]).toMatchObject({ color: "w", fullmove: 13 });
  expect(formatMoves("4k3/8/8/8/8/8/8/4K3 b - - 0 12", ["Kd7", "Kd2"])).toBe("12... Kd7 13. Kd2");
});
test("underboard tabs keep exactly one panel open and every panel mounted", () => {
  const tabs = [{ id: "a", label: "A", content: <p>alpha</p> }, { id: "b", label: "B", content: <p>beta</p> }];
  const html = renderToStaticMarkup(<UnderTabs tabs={tabs} open="b" onOpen={() => {}} />);
  expect(html).toContain('id="under-a" role="region" aria-labelledby="under-a-tab" class="under-tab-panel" hidden=""');
  expect(html).toMatch(/id="under-b" role="region" aria-labelledby="under-b-tab" class="under-tab-panel">/);
  expect(html).toContain('aria-expanded="true" aria-controls="under-b"'); expect(html).toContain("alpha");
});
test("every board page uses the frame; quiz pages show engine lines only after the reveal", () => {
  for (const page of ["AnalyzePage", "ReviewPage", "SocraticPage", "TrainPage"]) expect(readFileSync(new URL(`../../web/pages/${page}.tsx`, import.meta.url), "utf8")).toContain("<BoardFrame");
  const socratic = readFileSync(new URL("../../web/pages/SocraticPage.tsx", import.meta.url), "utf8"), train = readFileSync(new URL("../../web/pages/TrainPage.tsx", import.meta.url), "utf8");
  expect(socratic.match(/<PvLines/g)).toHaveLength(1); expect(socratic).toContain("{revealed && <PvLines");
  expect(train.match(/<PvLines/g)).toHaveLength(1); expect(train).toContain("{result && <PvLines");
  expect(train).toContain("if (!state.result || !view) return;");
});
test("lesson pages bound each explanation level and retain the complete text", () => {
  const text = Array.from({ length: 220 }, (_, i) => `word${i}`).join(" ");
  for (const [level, size] of [["beginner", 40], ["intermediate", 65], ["advanced", 110]] as const) {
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
