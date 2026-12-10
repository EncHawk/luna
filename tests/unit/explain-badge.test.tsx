import { expect, test } from "bun:test";
import { renderToStaticMarkup } from "react-dom/server";
import { START_FEN } from "../../shared/constants";
import { Position } from "../../server/chess/position";
import { Board } from "../../web/components/board/Board";
import { ExplainBadge, explainBadgePosition, explainFromBadge, lastMoveBadge, revealBadge } from "../../web/components/board/ExplainBadge";

const read = (path: string) => Bun.file(new URL(path, import.meta.url)).text();

test("badge position: square top-centre in percent, flipped for Black", () => {
  expect(explainBadgePosition("e4", "w")).toEqual({ left: 56.25, top: 50, inside: false });
  expect(explainBadgePosition("e4", "b")).toEqual({ left: 43.75, top: 37.5, inside: false });
  expect(explainBadgePosition("h1", "w")).toEqual({ left: 93.75, top: 87.5, inside: false });
  expect(explainBadgePosition("a1", "b")).toEqual({ left: 93.75, top: 0, inside: true });
});

test("badge stays on the board for the top displayed rank in both orientations", () => {
  for (const file of "abcdefgh") {
    expect(explainBadgePosition(`${file}8` as "a8", "w").inside).toBe(true);
    expect(explainBadgePosition(`${file}1` as "a1", "b").inside).toBe(true);
    expect(explainBadgePosition(`${file}7` as "a7", "w").inside).toBe(false);
    expect(explainBadgePosition(`${file}8` as "a8", "b").inside).toBe(false);
  }
  for (const square of ["a1", "h8", "d5"] as const) for (const orientation of ["w", "b"] as const) {
    const { left, top } = explainBadgePosition(square, orientation);
    expect(left).toBeGreaterThan(0); expect(left).toBeLessThan(100);
    expect(top).toBeGreaterThanOrEqual(0); expect(top).toBeLessThan(100);
  }
});

test("Analyze/Review badge: last-move destination, hidden while previewing or loading", () => {
  expect(lastMoveBadge({ uci: "g1f3", san: "Nf3" }, false)).toEqual({ square: "f3", san: "Nf3" });
  expect(lastMoveBadge({ uci: "e1g1", san: "O-O" }, false)).toEqual({ square: "g1", san: "O-O" });
  expect(lastMoveBadge({ uci: "e7e8q", san: "e8=Q+" }, false)).toEqual({ square: "e8", san: "e8=Q+" });
  expect(lastMoveBadge({ uci: "g1f3", san: "Nf3" }, true)).toBeNull();
  expect(lastMoveBadge(undefined, false)).toBeNull();
  expect(lastMoveBadge(null, false)).toBeNull();
});

test("Socratic/Train badge: only after the reveal, on the best move's origin", () => {
  const best = { from: "g1" as const, to: "f3", san: "Nf3" };
  expect(revealBadge(best, false)).toBeNull();
  expect(revealBadge(undefined, true)).toBeNull();
  expect(revealBadge(best, true)).toEqual({ square: "g1", san: "Nf3" });
});

test("clicking the badge opens the explanation tab and starts an explanation once", () => {
  const opened: string[] = [], selectors: string[] = [];
  const button = { disabled: false, label: "Explain", clicks: 0, getAttribute() { return this.label; }, click() { this.clicks++; } };
  const root = { querySelector: (selector: string) => { selectors.push(selector); return button; } } as unknown as Document;
  explainFromBadge(id => opened.push(id), root);
  expect(opened).toEqual(["explain"]);
  expect(selectors).toEqual(["#under-explain [data-explain-action]"]);
  expect(button.clicks).toBe(1);
  // Already explaining: the same button now stops it, so the badge must not press it.
  button.label = "Stop explanation"; explainFromBadge(() => {}, root); expect(button.clicks).toBe(1);
  button.label = "Explain"; button.disabled = true; explainFromBadge(() => {}, root); expect(button.clicks).toBe(1);
  // No DOM (server render) still switches the tab.
  explainFromBadge(id => opened.push(id), undefined);
  expect(opened).toEqual(["explain", "explain"]);
});

test("badge markup: accessible label, anchored inside on the top rank", () => {
  const html = renderToStaticMarkup(<ExplainBadge spot={{ square: "f3", san: "Nf3" }} orientation="w" onExplain={() => {}} />);
  expect(html).toContain('aria-label="Explain Nf3"');
  expect(html).toContain('title="Explain Nf3"');
  expect(html).toContain('type="button"');
  expect(html).toContain("left:68.75%;top:62.5%");
  expect(html).not.toContain("explain-badge-anchor inside");
  expect(html).toContain('aria-hidden="true"');
  const top = renderToStaticMarkup(<ExplainBadge spot={{ square: "e8", san: "e8=Q" }} orientation="w" onExplain={() => {}} />);
  expect(top).toContain("explain-badge-anchor inside");
  expect(top).toContain('aria-label="Explain e8=Q"');
});

test("Board draws the badge through its overlay prop, inside the board shell", () => {
  const view = Position.fromStrictFen(START_FEN).view();
  const html = renderToStaticMarkup(<Board board={view.board} legalMoves={view.legalMoves} turn={view.turn} orientation="w" interactive={false} onMove={() => {}} highlights={["g1"]}
    overlay={<ExplainBadge spot={{ square: "g1", san: "Nf3" }} orientation="w" onExplain={() => {}} />} prefs={{ animation: false }} />);
  const shell = html.indexOf("board-shell"), badge = html.indexOf('aria-label="Explain Nf3"');
  expect(shell).toBeGreaterThanOrEqual(0);
  expect(badge).toBeGreaterThan(shell);
  expect(html).toContain('class="selected-square"');
});

test("badge CSS: no animation or transition under prefers-reduced-motion", async () => {
  const css = await read("../../web/components/board/ExplainBadge.css");
  const reduced = css.slice(css.indexOf("@media (prefers-reduced-motion: reduce)"));
  expect(reduced).toContain("animation: none");
  expect(reduced).toContain("transition: none");
  expect(css).toMatch(/\.explain-badge-layer \{[^}]*pointer-events: none/);
  expect(css).toMatch(/\.board-shell \.explain-badge \{[^}]*pointer-events: auto/);
});

test("pages wire the badge: last move on Analyze/Review, best-move origin on Socratic/Train", async () => {
  const analyze = await read("../../web/pages/AnalyzePage.tsx"), review = await read("../../web/pages/ReviewPage.tsx");
  const socratic = await read("../../web/pages/SocraticPage.tsx"), train = await read("../../web/pages/TrainPage.tsx");
  const overlay = "overlay={badge && <ExplainBadge spot={badge} orientation={orientation} onExplain={() => explainFromBadge(setOpenTab)} />}";
  for (const page of [analyze, review, socratic, train]) expect(page).toContain(overlay);
  expect(analyze).toContain("lastMoveBadge(last, !!preview || state.loading)");
  expect(review).toContain("lastMoveBadge(selected ? last : null, review?.id !== id || explore.loading || !!line)");
  expect(socratic).toContain("revealBadge(revealed ? state.result!.bestMove : null, revealed)");
  expect(socratic).toContain("badge ? [...new Set([...(highlight?.squares ?? []), badge.square])]");
  expect(train).toContain("revealBadge(state.result?.answer.bestMove, !!state.result && !!state.current)");
  expect(train).toContain("highlights={badge ? [badge.square] : []}");
});
