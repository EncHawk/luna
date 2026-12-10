import { expect, test } from "bun:test";
import { renderToStaticMarkup } from "react-dom/server";
import { lessonPages } from "../../web/components/LessonText";
import { NarrationPanel } from "../../web/components/NarrationPanel";
import { START_FEN } from "../../shared/constants";
for (const level of ["beginner", "intermediate", "advanced"] as const) test(`compact ${level} pages bound prose, claims and unbroken paths without dropping text`, () => {
  const text = `${"W".repeat(600)} ${"Compare verified ideas. ".repeat(100)}`;
  const pages = lessonPages(text, level, true), cap = { beginner: 80, intermediate: 110, advanced: 140 }[level];
  expect(pages.length).toBeGreaterThan(1);
  expect(pages.every(page => page.length <= cap)).toBe(true);
  expect(pages.join("").replace(/\s/g, "")).toBe(text.replace(/\s/g, ""));
  expect(lessonPages("word ".repeat(100), level)[0]!.split(" ")).toHaveLength({ beginner: 30, intermediate: 45, advanced: 60 }[level]);
});
test("compact mode is explicit, retains the shared level/source and collapses secondary actions", () => {
  const props = { fen: START_FEN, disabled: false, onHighlight: () => {} };
  const full = renderToStaticMarkup(<NarrationPanel {...props} />);
  expect(full).not.toContain("narration-compact"); expect(full).toContain("What is threatened?");
  const compact = renderToStaticMarkup(<NarrationPanel {...props} compact />);
  for (const label of ["narration-compact", 'aria-label="Explanation level"', 'aria-label="No narration result yet"', 'aria-label="Explanation view"', "More actions"]) expect(compact).toContain(label);
  expect(compact).not.toContain("What is threatened?"); expect(compact).not.toContain("overflow: auto");
});
