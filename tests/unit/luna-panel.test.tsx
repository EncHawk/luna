import { expect, test } from "bun:test";
import { renderToStaticMarkup } from "react-dom/server";
import { START_FEN } from "../../shared/constants";
import { LunaPanel } from "../../web/components/LunaPanel";
import { moveTopic } from "../../web/components/lunaTopics";
import { explorePlayed, gameTree } from "../../web/state/explore";

const explainButtons = (html: string) => [...html.matchAll(/<button[^>]*data-explain-action=""[^>]*>([^<]*)</g)].map(m => m[1]);
test("the explain shortcut asks about the played move when there is one, otherwise the position", () => {
  expect(explainButtons(renderToStaticMarkup(<LunaPanel fen={START_FEN} orientation="w" />))).toEqual(["Explain this position"]);
  const html = renderToStaticMarkup(<LunaPanel fen={START_FEN} orientation="w" topic={moveTopic({ san: "e4", by: "w" })} />);
  expect(explainButtons(html)).toEqual(["Explain e4"]);
  expect(html).toContain("Explain this position");
  expect(html).toContain("What is threatened?");
  expect(renderToStaticMarkup(<LunaPanel fen={undefined} orientation="w" />)).toContain('disabled=""');
});
test("a side line's last moves carry the positions they were played from", () => {
  const plies = [{ ply: 1, uci: "e2e4", san: "e4", fenBefore: START_FEN, fenAfter: "after-e4" }, { ply: 2, uci: "e7e5", san: "e5", fenBefore: "after-e4", fenAfter: "after-e5" }];
  const state = { tree: gameTree(plies), line: ["e2e4", "e7e5"], cursor: 2, initialFen: START_FEN };
  expect(explorePlayed(state, 2)).toEqual([{ san: "e5", uci: "e7e5", fenBefore: "after-e4" }, { san: "e4", uci: "e2e4", fenBefore: START_FEN }]);
  expect(explorePlayed({ ...state, cursor: 0 }, 2)).toEqual([]);
});
