import { expect, test } from "bun:test";
import { renderToStaticMarkup } from "react-dom/server";
import { EvalGraph, GRAPH_PAD, evalText, graphPoints, keyTarget, moveLabel, nearestPly, plyX, selectPly, tooltipText, whiteAfter, winY } from "../../web/components/EvalGraph";
import type { Classification, ReviewPly, Score } from "../../shared/types";

const score = (cp: number | null, mate: number | null = null): Score => ({ cp, mate, winPct: 50 });
/** Minimal ReviewPly: only the fields the graph reads are meaningful. */
function reviewPly(ply: number, winAfter: number, classification: Classification = "good", after: Partial<ReviewPly["afterAnalysis"]> = {}): ReviewPly {
  const color = ply % 2 ? "w" : "b", fullmove = Math.ceil(ply / 2);
  const analysis = { fen: "", depth: 12, multipv: 1, engine: "test", terminal: null, winner: null, evidence: null, score: score(0), lines: [] };
  return { ply, color, san: color === "w" ? "e4" : "Nxd3", uci: "e2e4", fenBefore: `8/8/8/8/8/8/8/8 ${color} - - 0 ${fullmove}`, fenAfter: "", winBefore: 50, winAfter, loss: 0, accuracy: 100, classification, flags: [], tags: [], analysis, afterAnalysis: { ...analysis, ...after } } as unknown as ReviewPly;
}

test("points keep White up after either mover, scale with the container and sort by ply", () => {
  expect(whiteAfter(reviewPly(1, 80))).toBe(80); expect(whiteAfter(reviewPly(2, 80))).toBe(20);
  const points = graphPoints([reviewPly(2, 80), reviewPly(1, 80)], 4, 400, 100);
  expect(points.map(p => p.ply)).toEqual([1, 2]); expect(points.map(p => p.x)).toEqual([100, 200]); expect(points.map(p => p.y)).toEqual([20, 80]);
  const padded = graphPoints([reviewPly(1, 100), reviewPly(4, 100)], 4, 212, 112, GRAPH_PAD);
  expect(padded.map(p => [p.x, p.y])).toEqual([[56, 6], [206, 106]]);
  expect(winY(150, 100)).toBe(0); expect(winY(-5, 100)).toBe(100); expect(plyX(0, 0, 300)).toBe(0);
});

test("pointer positions snap to the nearest reviewed ply, including the starting position", () => {
  const plies = [1, 2, 3, 4, 5, 6, 7, 8], total = 80, width = 812;
  expect(nearestPly(plyX(5, total, width, GRAPH_PAD), plies, total, width, GRAPH_PAD)).toBe(5);
  expect(nearestPly(plyX(5, total, width, GRAPH_PAD) + 4.9, plies, total, width, GRAPH_PAD)).toBe(5);
  expect(nearestPly(plyX(5, total, width, GRAPH_PAD) + 5.1, plies, total, width, GRAPH_PAD)).toBe(6);
  expect(nearestPly(0, plies, total, width, GRAPH_PAD)).toBe(0);
  expect(nearestPly(-50, plies, total, width, GRAPH_PAD)).toBe(0);
  expect(nearestPly(width, plies, total, width, GRAPH_PAD)).toBe(8); // past the reviewed range while a review is running
  expect(nearestPly(300, [], total, width, GRAPH_PAD)).toBe(0);
});

test("graph keys step exactly one ply and selection fires only on change", () => {
  expect(keyTarget("ArrowRight", 23, 80)).toBe(24); expect(keyTarget("ArrowLeft", 24, 80)).toBe(23);
  expect(keyTarget("ArrowLeft", 0, 80)).toBe(0); expect(keyTarget("ArrowRight", 80, 80)).toBe(80);
  expect(keyTarget("Home", 40, 80)).toBe(0); expect(keyTarget("End", 4, 80)).toBe(80);
  for (const key of ["ArrowUp", "ArrowDown", "Enter", "a"]) expect(keyTarget(key, 4, 80)).toBeNull();
  const calls: number[] = [];
  expect(selectPly(12, 11, ply => calls.push(ply))).toBe(true);
  expect(selectPly(12, 12, ply => calls.push(ply))).toBe(false);
  expect(selectPly(null, 12, ply => calls.push(ply))).toBe(false);
  expect(calls).toEqual([12]);
});

test("tooltip names the move, its classification glyph and a White-relative eval", () => {
  expect(moveLabel(reviewPly(48, 10))).toBe("24... Nxd3"); expect(moveLabel(reviewPly(1, 50))).toBe("1. e4");
  expect(tooltipText(reviewPly(48, 10, "blunder", { score: score(-130) }))).toBe("24... Nxd3?? · Blunder · −1.3");
  expect(tooltipText(reviewPly(47, 40, "mistake", { score: score(-40) }))).toBe("24. e4? · Mistake · −0.4");
  expect(tooltipText(reviewPly(3, 60, "inaccuracy", { score: score(130) }))).toBe("2. e4?! · Inaccuracy · +1.3");
  expect(tooltipText(reviewPly(5, 99, "best", { score: score(null, 3) }))).toBe("3. e4 · Best · M3");
  expect(evalText({ score: score(null, -2), terminal: null })).toBe("−M2");
  expect(evalText({ score: null, terminal: "checkmate" })).toBe("#");
  expect(evalText({ score: null, terminal: null }, 62.4)).toBe("62%");
  expect(evalText({ score: score(0), terminal: null })).toBe("0.0");
});

test("rendered graph has a literal heading, coloured error dots, a cursor and two-tone area", () => {
  const plies = Array.from({ length: 84 }, (_, i) => reviewPly(i + 1, 50 + (i % 7) * 5, (["good", "inaccuracy", "mistake", "blunder"] as const)[i % 4]));
  const html = renderToStaticMarkup(<EvalGraph plies={plies} total={84} selectedPly={48} onSelect={() => {}} />);
  expect(html).toContain("<h2>Evaluation for White</h2>"); expect(html).not.toMatch(/\$\{?color|\{color\}/);
  expect(html.match(/class="eval-graph-hit"/g)).toHaveLength(84);
  expect(html.match(/eval-graph-dot (inaccuracy|mistake|blunder) marked/g)!.length).toBe(63);
  expect(html).toContain('eval-graph-dot blunder marked selected" data-ply="48"'); expect(html).toContain('data-cursor-ply="48"');
  expect(html).toContain('aria-valuenow="48"'); expect(html).toContain('aria-valuetext="24... Nxd3?? · Blunder · 0.0"');
  expect(html).toContain('class="eval-graph-area white"'); expect(html).toContain('class="eval-graph-area black"');
  expect(html).not.toContain("overflow:auto"); expect(html).not.toContain('role="tooltip"');
});
