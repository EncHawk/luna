import { expect, test } from "bun:test";
import { renderToStaticMarkup } from "react-dom/server";
import { lessonPages, lessonSentences } from "../../web/components/LessonText";
import { NarrationPanel } from "../../web/components/NarrationPanel";
import { START_FEN } from "../../shared/constants";
for (const level of ["beginner", "intermediate", "advanced"] as const) test(`compact ${level} pages bound prose, claims and unbroken paths without dropping text`, () => {
  const text = `${"W".repeat(600)} ${"Compare verified ideas. ".repeat(100)}`;
  const pages = lessonPages(text, level, true), cap = { beginner: 220, intermediate: 330, advanced: 440 }[level];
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

const prose = "Your move Qc7+ is classified as blunder. Nc1 opens bishop on f1 against knight on a6. Qc7+ allows Kxc7. Your eval fell from −0.5 to −6.9 after 17... Qg5. Best was b4!";
test("explanations split into whole sentences without breaking decimals or SAN", () => {
  expect(lessonSentences(prose)).toEqual(["Your move Qc7+ is classified as blunder.", "Nc1 opens bishop on f1 against knight on a6.", "Qc7+ allows Kxc7.", "Your eval fell from −0.5 to −6.9 after 17... Qg5.", "Best was b4!"]);
});
for (const level of ["beginner", "intermediate", "advanced"] as const) test(`${level} pages end on sentence boundaries; caps are maximums and the measured fit only shrinks pages`, () => {
  const sentences = lessonSentences(prose), isWhole = (page: string) => lessonSentences(page).every(s => sentences.includes(s));
  const roomy = lessonPages(prose, level, true, () => true);
  expect(roomy.every(isWhole)).toBe(true); expect(roomy.join(" ")).toBe(prose);
  expect(roomy.length).toBeLessThanOrEqual(level === "beginner" ? 3 : 2); // no one-line pages when there is room
  const tight = lessonPages(prose, level, true, page => page.length <= 60);
  expect(tight.every(isWhole)).toBe(true); expect(tight.join(" ")).toBe(prose);
  expect(tight.length).toBeGreaterThanOrEqual(roomy.length);
  // A lone sentence that does not fit keeps its own page instead of being cut.
  expect(lessonPages(prose, level, true, () => false)).toEqual(sentences);
});
