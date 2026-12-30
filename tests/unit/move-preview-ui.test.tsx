import { expect, test } from "bun:test";
import { renderToStaticMarkup } from "react-dom/server";
import { START_FEN } from "../../shared/constants";
import type { Line } from "../../shared/types";
import { MoveRefDelegate } from "../../web/components/board/MoveRefDelegate";
import { MovePreviewProvider, PreviewMove } from "../../web/components/board/preview";
import { PvLines } from "../../web/components/PvLines";

const line: Line = { rank: 1, move: { uci: "e2e4", san: "e4" } as Line["move"], score: { cp: 30, mate: null, winPct: 65 }, depth: 18, pvUci: ["e2e4", "e7e5", "g1f3"], pvSan: ["e4", "e5", "Nf3"] };
const noop = () => {};

test("PvLines without preview props keeps its original markup and disabled attribute", () => {
  const html = renderToStaticMarkup(<PvLines lines={[line]} loading={false} disabled onHover={noop} onPlay={noop} />);
  expect(html).toContain("<strong>e4</strong> e5 Nf3"); expect(html).toContain(" disabled=\"\""); expect(html).not.toContain("data-pv-ply"); expect(html).not.toContain("aria-disabled");
  const unprovided = renderToStaticMarkup(<PvLines lines={[line]} loading={false} disabled={false} onHover={noop} fen={START_FEN} />);
  expect(unprovided).not.toContain("data-pv-ply"); // fen alone does nothing without a provider
});
test("PvLines inside a provider exposes one previewable token per move and stays hoverable while busy", () => {
  const html = renderToStaticMarkup(<MovePreviewProvider orientation="w"><PvLines lines={[line]} loading={false} disabled onHover={noop} onPlay={noop} fen={START_FEN} /></MovePreviewProvider>);
  expect(html).toContain('<strong data-pv-ply="0">e4</strong>'); expect(html).toContain('<span data-pv-ply="1">e5</span>'); expect(html).toContain('<span data-pv-ply="2">Nf3</span>');
  expect(html).toContain('aria-disabled="true"'); expect(html).not.toContain(" disabled=\"\""); expect(html).toContain("preview-trigger");
  expect(html).toContain("Play e4 (line 1, +0.30: e4 e5 Nf3"); expect(html.match(/<button/g)).toHaveLength(1);
});
test("PreviewMove is a plain element without a provider and a focusable trigger with one", () => {
  const props = { fenBefore: START_FEN, line: ["e2e4", "e7e5"], label: "Line 1" };
  expect(renderToStaticMarkup(<PreviewMove {...props}>e4</PreviewMove>)).toBe("<span>e4</span>");
  expect(renderToStaticMarkup(<PreviewMove {...props} as="button">e4</PreviewMove>)).toBe('<button type="button">e4</button>');
  const wired = renderToStaticMarkup(<MovePreviewProvider orientation="w"><PreviewMove {...props}>e4</PreviewMove><PreviewMove {...props} as="button" className="x">e5</PreviewMove></MovePreviewProvider>);
  expect(wired).toContain('<span class="preview-trigger" tabindex="0">e4</span>'); expect(wired).toContain('<button class="preview-trigger x" type="button">e5</button>');
});
test("narration MoveRefDelegate still renders its children with or without a page provider", () => {
  const refs = [{ id: "m1", san: "e4", start: 0, end: 2, fenBefore: START_FEN, line: ["e2e4"], lineSan: ["e4"], role: "played" as const }];
  const body = <p><span data-move-ref="m1">e4</span></p>;
  const alone = renderToStaticMarkup(<MoveRefDelegate moveRefs={refs} orientation="w" className="n">{body}</MoveRefDelegate>);
  const shared = renderToStaticMarkup(<MovePreviewProvider orientation="w"><MoveRefDelegate moveRefs={refs} orientation="w" className="n">{body}</MoveRefDelegate></MovePreviewProvider>);
  expect(alone).toBe('<div class="n"><p><span data-move-ref="m1">e4</span></p></div>'); expect(shared).toBe(alone);
});
test("Prep Studio and Analyze mount one page-level provider and feed PvLines a fen", async () => {
  const read = (path: string) => Bun.file(new URL(`../../${path}`, import.meta.url)).text();
  const [openings, analyze, panels] = await Promise.all([read("web/pages/OpeningsPage.tsx"), read("web/pages/AnalyzePage.tsx"), read("web/components/prep/PrepPanels.tsx")]);
  for (const source of [openings, analyze]) { expect(source.match(/<MovePreviewProvider orientation=\{orientation\}>/g)).toHaveLength(1); expect(source).toContain("</MovePreviewProvider>"); }
  expect(openings).toContain("<PvLines lines={engineShown.lines}"); expect(openings).toContain("fen={walk.view?.fen ?? analysis!.fen}"); expect(openings).toContain("onPlay={playShown}"); expect(openings).toContain("onHover={setHoverPv}");
  expect(openings).toContain("<PreviewMove as=\"button\" target={exploredTarget("); expect(openings).toContain("onClick={() => navigate(result.path)}");
  expect(analyze).toContain("state.analysis.fen"); expect(analyze).toContain("state.setHover"); // hover arrow kept
  expect(panels).toContain("<MoveRefDelegate"); // narration keeps using the delegate, which now sits on the shared popup
});
