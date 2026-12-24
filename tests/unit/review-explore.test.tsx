import { afterEach, expect, spyOn, test } from "bun:test";
import { renderToStaticMarkup } from "react-dom/server";
import { api } from "../../web/api/client";
import { TreeMoveTable } from "../../web/components/frame/TreeMoveTable";
import { MoveList } from "../../web/components/MoveList";
import { exploreGamePly, exploreLastMove, gameTree, useExploreStore } from "../../web/state/explore";
import { useReviewStore } from "../../web/state/review";
import { addLine, EMPTY_TREE, mainContinuation, moveListModel, setComment, toggleNag } from "../../web/state/tree";
import { parsePgnText } from "../../server/chess/pgn";
import { Position } from "../../server/chess/position";
import { START_FEN } from "../../shared/constants";
import type { Game, HistoryEntry, ReviewPly } from "../../shared/types";

const parsed = parsePgnText("1. e4 e5 2. Nf3 Nc6 3. Bb5 *")[0]!;
const { pgn: _pgn, ...data } = parsed;
const game: Game = { ...data, id: "g", source: "pgn", plyCount: 5 };
const mocks: { mockRestore(): void }[] = [];
afterEach(() => { useExploreStore.getState().exit(); useReviewStore.setState({ review: null, game: null, view: null, selectedPly: 0, error: null }); for (const m of mocks.splice(0)) m.mockRestore(); });
function entries(ucis: string[], fen = START_FEN): HistoryEntry[] {
  let pos = Position.fromStrictFen(fen);
  return ucis.map(uci => { const san = pos.legalMoves().find(m => m.uci === uci)!.san; pos = pos.play(uci); return { uci, san, fen: pos.fen() }; });
}
function backend() {
  mocks.push(spyOn(api, "position").mockImplementation(async ({ fen, moves }) => {
    const history = entries(moves ?? [], fen);
    return { ...Position.fromStrictFen(history.at(-1)?.fen ?? fen).view(), history };
  }));
}
function reviewed(index: number): ReviewPly {
  const entry = game.plies[index]!, pos = Position.fromStrictFen(entry.fenBefore), move = pos.legalMoves().find(m => m.uci === entry.uci)!;
  const analysis = { fen: pos.fen(), depth: 16, multipv: 1, engine: "test", terminal: null, winner: null, evidence: null, score: { cp: 0, mate: null, winPct: 50 }, lines: [] };
  return { ...entry, color: pos.turn, move, winBefore: 50, winAfter: 30, loss: 20, accuracy: 40, classification: "blunder", flags: [], bestMove: move, tags: [], analysis, afterAnalysis: analysis };
}

test("tree move table renders side lines in parentheses, comments in italics and NAG glyphs", () => {
  let tree = addLine(EMPTY_TREE, [], entries(["e2e4", "e7e5", "g1f3"]));
  tree = addLine(tree, ["e2e4"], entries(["c7c5"], entries(["e2e4"])[0]!.fen));
  tree = toggleNag(setComment(tree, ["e2e4", "e7e5"], "Solid"), ["e2e4", "c7c5"], 1);
  const html = renderToStaticMarkup(<TreeMoveTable label="Moves" rows={moveListModel(tree, ["e2e4", "c7c5"], START_FEN)} atStart={false} onSelect={() => {}} onStart={() => {}} />);
  expect(html).toContain('class="move-table"');
  expect(html).toMatch(/<em class="move-note">Solid<\/em>/);
  expect(html).toMatch(/variation-paren[^>]*>\(<\/span><button[^>]*class="variation-move "[^>]*aria-current="step"[^>]*><span class="variation-number">1\.\.\.<\/span>c5!/);
  expect(html).toContain('role="group" aria-label="Side line"');
  expect(html.match(/aria-current="step"/g)).toHaveLength(1);
});

test("Review move list keeps classifications on game moves and marks explored moves as a side line", () => {
  const branch = addLine(gameTree(game.plies), ["e2e4", "e7e5"], entries(["f1c4"], game.plies[1]!.fenAfter));
  const html = renderToStaticMarkup(<MoveList initialFen={game.initialFen} plies={game.plies} reviewed={[reviewed(2)]} tree={branch} current={["e2e4", "e7e5", "f1c4"]} onSelect={() => {}} onStart={() => {}} />);
  expect(html).toContain("move-cell blunder"); expect(html).toContain('Nf3<span class="glyph-tile">??</span>');
  expect(html).toContain("Blunder (−20.0). Best was Nf3.");
  expect(html).toMatch(/class="variation-move side-line"[^>]*aria-current="step"[^>]*><span class="variation-number">2\.<\/span>Bc4/);
  expect(html).toContain("side line, not reviewed");
});

test("exploring a side line never modifies the stored review, and back to game discards it", async () => {
  backend();
  const review = { id: "r", gameId: "g", status: "done" as const, plies: [reviewed(0), reviewed(1), reviewed(2)] };
  useReviewStore.setState({ game, review: review as never, selectedPly: 2 });
  const snapshot = JSON.stringify({ game: useReviewStore.getState().game, review: useReviewStore.getState().review }), gameRef = useReviewStore.getState().game;
  const x = useExploreStore.getState();
  expect(await x.begin(game, 2, "g1f3")).toBe(false); // the game's own move is not a side line
  expect(useExploreStore.getState().active).toBe(false);
  expect(await x.begin(game, 2, "f1c4")).toBe(true);
  let state = useExploreStore.getState();
  expect(state.line).toEqual(["e2e4", "e7e5", "f1c4"]); expect(state.cursor).toBe(3); expect(exploreGamePly(state)).toBeNull();
  expect(mainContinuation(state.tree, [])).toEqual(game.plies.map(p => p.uci));
  await useExploreStore.getState().play("g8f6"); await useExploreStore.getState().play("d2d3");
  state = useExploreStore.getState();
  expect(state.line).toEqual(["e2e4", "e7e5", "f1c4", "g8f6", "d2d3"]); expect(exploreLastMove(state)?.san).toBe("d3");
  // One ply at a time back across the branch point (onto game moves) and forward into the side line again.
  await useExploreStore.getState().step(-1); await useExploreStore.getState().step(-1); await useExploreStore.getState().step(-1);
  state = useExploreStore.getState(); expect(state.cursor).toBe(2); expect(exploreGamePly(state)).toBe(2);
  expect(state.view?.fen).toBe(game.plies[1]!.fenAfter);
  await useExploreStore.getState().step(1);
  state = useExploreStore.getState(); expect(state.cursor).toBe(3); expect(exploreLastMove(state)?.san).toBe("Bc4");
  // Clicking a game move keeps the branch; the active line follows the game from there.
  await useExploreStore.getState().goToNode(["e2e4", "e7e5", "g1f3"]);
  state = useExploreStore.getState(); expect(exploreGamePly(state)).toBe(3); expect(state.line).toEqual(game.plies.map(p => p.uci));
  expect(JSON.stringify({ game: useReviewStore.getState().game, review: useReviewStore.getState().review })).toBe(snapshot);
  expect(useReviewStore.getState().game).toBe(gameRef);
  useExploreStore.getState().exit();
  expect(useExploreStore.getState()).toMatchObject({ active: false, line: [], cursor: 0, view: null, tree: { children: [] } });
});
