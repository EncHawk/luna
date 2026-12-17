import { expect, test } from "bun:test";
import { renderToStaticMarkup } from "react-dom/server";
import type { Score } from "../../shared/types";
import { EvalBar, evalLabel } from "../../web/components/EvalBar";
import { evalBarValue, settledEvalScore } from "../../web/hooks/evalBar";

const white: Score = { cp: 180, mate: null, winPct: 75 };
const black: Score = { cp: -200, mate: null, winPct: 20 };

test("a new position holds its last score and label through reset and streamed depths until done", () => {
  let displayed = settledEvalScore(null, white, true);
  for (const incoming of [null, black, { cp: 30, mate: null, winPct: 55 }, null]) {
    displayed = settledEvalScore(displayed, incoming, false);
    expect(displayed).toBe(white);
    expect(evalLabel(displayed)).toBe("+1.80");
  }
  displayed = settledEvalScore(displayed, black, true);
  expect(displayed).toBe(black);
  expect(evalLabel(displayed)).toBe("-2.00");
});

test("the first search stays neutral until completed, including high-depth progress", () => {
  let displayed: Score | null = null;
  for (const incoming of [null, white, black]) displayed = settledEvalScore(displayed, incoming, false);
  expect(displayed).toBeNull();
  const html = renderToStaticMarkup(<EvalBar score={white} orientation="w" loading settled={false} />);
  expect(html).toContain('aria-valuenow="50"');
  expect(html).toContain("height:50%");
  expect(html).toContain("—");
  expect(html).not.toContain("pulsing");
  expect(settledEvalScore(displayed, black, true)).toBe(black);
});

test("idle, stopped and failed searches do not accept their partial score", () => {
  for (const status of ["idle", "loading", "error"]) {
    expect(settledEvalScore(white, black, status === "done")).toBe(white);
    expect(settledEvalScore(white, null, status === "done")).toBe(white);
  }
});

test("Review scores remain available and quiz pages can explicitly conceal a previous score", () => {
  expect(settledEvalScore(white, black, true)).toBe(black);
  expect(settledEvalScore(white, null, true)).toBeNull();
  const html = renderToStaticMarkup(<EvalBar score={null} orientation="b" loading={false} />);
  expect(html).toContain('aria-valuenow="50"');
  expect(html).toContain("—");
});

test("the fill advances linearly for 500ms, from neutral or in either direction", () => {
  for (const [from, to] of [[50, 75], [75, 20], [20, 100], [100, 0]] as const) {
    expect(evalBarValue(from, to, -10)).toBe(from);
    expect(evalBarValue(from, to, 0)).toBe(from);
    expect(evalBarValue(from, to, 125)).toBe(from + (to - from) / 4);
    expect(evalBarValue(from, to, 250)).toBe((from + to) / 2);
    expect(evalBarValue(from, to, 375)).toBe(from + (to - from) * .75);
    expect(evalBarValue(from, to, 500)).toBe(to);
    expect(evalBarValue(from, to, 750)).toBe(to);
  }
});

test("retargeting starts at the current visual value, even when direction reverses", () => {
  const visible = evalBarValue(50, 100, 200);
  expect(visible).toBe(70);
  expect(evalBarValue(visible, 0, 0)).toBe(visible);
  expect(evalBarValue(visible, 0, 250)).toBe(35);
  expect(evalBarValue(visible, 0, 500)).toBe(0);
});

test("mate labels and White-relative fill retain their meaning in both orientations", () => {
  for (const [mate, winPct, label] of [[3, 100, "M3"], [-2, 0, "−M2"], [0, 0, "M0"]] as const) {
    const score: Score = { cp: null, mate, winPct };
    expect(settledEvalScore(score, null, false)).toBe(score);
    for (const orientation of ["w", "b"] as const) {
      const html = renderToStaticMarkup(<EvalBar score={score} orientation={orientation} loading={false} />);
      expect(html).toContain(`aria-valuenow="${winPct}"`);
      expect(html).toContain(`height:${winPct}%`);
      expect(html).toContain(label);
      expect(html.includes("flipped")).toBe(orientation === "b");
    }
  }
});
