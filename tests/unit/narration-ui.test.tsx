import { expect, test } from "bun:test";
import { renderToStaticMarkup } from "react-dom/server";
import { LevelSelect } from "../../web/components/LevelSelect";
import { NarrationPanel } from "../../web/components/NarrationPanel";
import { Board } from "../../web/components/board/Board";
import { Position } from "../../server/chess/position";
import { START_FEN } from "../../shared/constants";
test("level selector and narration actions are labelled and played-move action is conditional", () => {
  const select = renderToStaticMarkup(<LevelSelect value="intermediate" onChange={() => {}} />);
  expect(select).toContain('aria-label="Explanation level"'); expect(select).toContain('value="intermediate" selected');
  const props = { fen: START_FEN, disabled: false, onHighlight: () => {} };
  const empty = renderToStaticMarkup(<NarrationPanel {...props} />);
  expect(empty).toContain("Explain this position"); expect(empty).toContain("What is threatened?"); expect(empty).not.toContain("Why was my move bad?");
  expect(renderToStaticMarkup(<NarrationPanel {...props} played={{ fen: START_FEN, move: "e2e4" }} />)).toContain("Why was my move bad?");
  expect(renderToStaticMarkup(<NarrationPanel {...props} disabled />)).toContain('disabled=""');
});
test("claim squares and arrows render on the server-described board", () => {
  const p = Position.fromStrictFen(START_FEN).view();
  const html = renderToStaticMarkup(<Board board={p.board} legalMoves={p.legalMoves} turn={p.turn} orientation="w" interactive highlights={["e2", "e4"]} arrows={[{ from: "e2", to: "e4" }]} onMove={() => {}} />);
  expect(html.match(/class="selected-square"/g)?.length).toBe(2); expect(html).toContain('marker-end="url(#');
});

test("review narration reuses the level and verified-claim panel with a move-specific action", () => {
  const html = renderToStaticMarkup(<NarrationPanel fen={START_FEN} disabled={false} review={{ id: "review", ply: 1 }} onHighlight={() => {}} />);
  expect(html).toContain("Explain this move"); expect(html).not.toContain("Explain this position"); expect(html).not.toContain("What is threatened?");
  expect(html).toContain('aria-label="Explanation level"'); expect(html).toContain('aria-label="Verified claims"');
  expect(renderToStaticMarkup(<NarrationPanel fen={undefined} disabled review={{ id: "review", ply: 0 }} onHighlight={() => {}} />)).toContain('disabled=""');
});
