import { afterEach, expect, spyOn, test } from "bun:test";
import { renderToStaticMarkup } from "react-dom/server";
import { api } from "../../web/api/client";
import { TreeMoveTable } from "../../web/components/frame/TreeMoveTable";
import { MoveList } from "../../web/components/MoveList";
import { exploreGamePly, exploreLastMove, gameTree, useExploreStore } from "../../web/state/explore";
import { streams } from "../../web/api/stream";
import { forgetAnalyses, recallAnalysis } from "../../web/state/analysisMemory";
import { BEST_MOVE_DEPTH } from "../../web/state/store";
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

/** A Stockfish stand-in: always recommends `best[fen]`, one update per depth. */
function engine(best: (fen: string) => string | null, asked: string[]) {
  mocks.push(spyOn(streams, "analysis").mockImplementation(async function* (fen, signal) {
    asked.push(fen);
    const pos = Position.fromStrictFen(fen), move = pos.legalMoves().find(m => m.uci === best(fen));
    const lines = (depth: number) => move ? [{ rank: 1, move, score: { cp: 20, mate: null, winPct: 52 }, depth, pvUci: [move.uci], pvSan: [move.san] }] : [];
    for (const depth of [1, BEST_MOVE_DEPTH, 18]) {
      await Bun.sleep(1); if (signal.aborted) throw new Error("aborted");
      yield { depth, nps: 1, lines: lines(depth) } as never;
    }
    throw new Error("the search should have been stopped once it was deep enough");
  }));
}
test("forward past the end of the game plays Stockfish's best move for each side and leaves the review alone", async () => {
  backend(); forgetAnalyses(); const asked: string[] = [];
  engine(fen => fen.includes(" b ") ? "a7a6" : "b5a4", asked);
  useReviewStore.setState({ game, review: null, selectedPly: 5 });
  const x = useExploreStore.getState, from = { game, ply: 5 };
  const first = x().forward(from); expect(x().searching).toBe(true);
  void x().forward(from); await first; // a held key does not start a second search
  expect(asked).toEqual([game.plies[4]!.fenAfter]);
  expect(x()).toMatchObject({ active: true, searching: false, cursor: 6 }); expect(exploreLastMove(x())?.san).toBe("a6");
  expect(exploreGamePly(x())).toBeNull(); // past the last move is a side line, not a reviewed ply
  await x().forward(from); expect(exploreLastMove(x())?.san).toBe("Ba4"); expect(x().line).toHaveLength(7);
  await x().step(-1); await x().step(-1); expect(exploreGamePly(x())).toBe(5); await x().step(1); await x().forward(from); // an existing move is followed, not searched again
  expect(x().cursor).toBe(7); expect(asked).toHaveLength(2);
  expect(useReviewStore.getState()).toMatchObject({ selectedPly: 5 }); expect(useReviewStore.getState().game).toBe(game);
});
test("a line already on screen is played at once; leaving cancels a search; a finished game plays nothing", async () => {
  backend(); forgetAnalyses(); const asked: string[] = [];
  engine(() => null, asked);
  const x = useExploreStore.getState, start = { id: "p", initialFen: START_FEN, plies: [] };
  const pos = Position.fromStrictFen(START_FEN), move = pos.legalMoves().find(m => m.uci === "e2e4")!, score = { cp: 30, mate: null, winPct: 53 };
  const known = { depth: 8, multipv: 1, score, lines: [{ rank: 1, move, score, depth: 8, pvUci: ["e2e4", "e7e5"], pvSan: ["e4", "e5"] }] };
  await x().forward({ game: start, ply: 0, known });
  expect(asked).toEqual([]); expect(exploreLastMove(x())?.san).toBe("e4");
  expect(recallAnalysis(x().view!.fen)).toMatchObject({ depth: 7, score }); // the rest of the line is shown for the new position
  const pending = x().forward({ game: start, ply: 0 }); expect(x().searching).toBe(true);
  x().exit(); await pending; expect(x()).toMatchObject({ active: false, searching: false, error: null });
  mocks.pop()!.mockRestore();
  mocks.push(spyOn(streams, "analysis").mockImplementation(async function* (fen) { yield { fen, depth: 0, multipv: 1, engine: "t", lines: [], score: null, terminal: "checkmate", winner: "w", evidence: null } as never; }));
  await x().forward({ game: { ...start, initialFen: "7k/6Q1/6K1/8/8/8/8/8 b - - 0 1" }, ply: 0 });
  expect(x()).toMatchObject({ active: false, searching: false, error: null });
});
