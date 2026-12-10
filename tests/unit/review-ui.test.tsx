import { ReviewPage } from "../../web/pages/ReviewPage";
import { afterEach, expect, spyOn, test } from "bun:test";
import { renderToStaticMarkup } from "react-dom/server";
import { isPgnInput } from "../../web/components/FenInput";
import { EvalGraph, graphPoints } from "../../web/components/EvalGraph";
import { MoveList } from "../../web/components/MoveList";
import { api } from "../../web/api/client";
import { reviewApi, reviewStreams, reviewStream } from "../../web/api/review";
import { useReviewStore } from "../../web/state/review";
import { reviewSchema } from "../../shared/schemas";
import { Position } from "../../server/chess/position";
import { parsePgnText } from "../../server/chess/pgn";
import { START_FEN } from "../../shared/constants";
import type { Game, Review, ReviewPly } from "../../shared/types";
const parsed = parsePgnText('[White "<img src=x onerror=evil()>"]\n\n1.e4 e5 *')[0]!;
const { pgn, ...data } = parsed;
const game: Game = { ...data, id: "g", source: "pgn", plyCount: 2 };
const empty: Review = { id: "r", gameId: "g", status: "running", depth: 16, multipv: 3, progress: { done: 0, total: 2 }, accuracy: { white: null, black: null }, counts: { best: 0, good: 0, inaccuracy: 0, mistake: 0, blunder: 0, only_move: 0 }, error: null, plies: [] };
function ply(index: number): ReviewPly {
  const entry = game.plies[index]!, pos = Position.fromStrictFen(entry.fenBefore), move = pos.legalMoves().find(m => m.uci === entry.uci)!;
  const analysis = { fen: pos.fen(), depth: 16, multipv: 3, engine: "test", terminal: null, winner: null, evidence: null, score: { cp: 0, mate: null, winPct: 50 }, lines: [{ rank: 1, move, score: { cp: 0, mate: null, winPct: 50 }, depth: 16, pvUci: [move.uci], pvSan: [move.san] }] };
  return { ...entry, color: pos.turn, move, winBefore: 70, winAfter: index ? 20 : 80, loss: 10, accuracy: 60, classification: "mistake", flags: [], bestMove: move, tags: ["positional"], analysis, afterAnalysis: { ...analysis, fen: entry.fenAfter } };
}
const mocks: { mockRestore(): void }[] = [];
afterEach(() => { useReviewStore.getState().stop(); useReviewStore.setState({ review: null, game: null, view: null, selectedPly: 0, error: null }); for (const mock of mocks.splice(0)) mock.mockRestore(); });
test("graph keeps White orientation after either mover; points and moves are keyboard-accessible", () => {
  const plies = [ply(0), ply(1)], points = graphPoints(plies, 2);
  expect(points.map(p => p.y)).toEqual([24, 24]); expect(points.map(p => p.x)).toEqual([300, 600]);
  const graph = renderToStaticMarkup(<EvalGraph plies={plies} total={2} selectedPly={1} onSelect={() => {}} />);
  expect(graph).toContain('tabindex="0"'); expect(graph).toContain('aria-label="Ply 1, White 80 percent"');
  const list = renderToStaticMarkup(<MoveList plies={game.plies} reviewed={plies} selectedPly={1} onSelect={() => {}} />);
  expect(list).toContain('aria-current="step"'); expect(list).toContain("e4?"); expect(list).toContain("mistake");
});
test("load applies progress and deduplicates replayed plies, then accepts server summary", async () => {
  mocks.push(spyOn(reviewApi, "get").mockResolvedValue(empty), spyOn(reviewApi, "game").mockResolvedValue(game), spyOn(api, "position").mockResolvedValue(Position.fromStrictFen(START_FEN).view()));
  const final = { ...empty, status: "done" as const, plies: [ply(0)], progress: { done: 1, total: 2 } };
  mocks.push(spyOn(reviewStreams, "events").mockImplementation(async function* () { yield { event: "move", data: ply(0) }; yield { event: "move", data: ply(0) }; expect(useReviewStore.getState().review!.plies).toHaveLength(1); yield { event: "progress", data: { done: 1, total: 2 } }; yield { event: "done", data: final }; }));
  await useReviewStore.getState().load("r"); expect(useReviewStore.getState().review).toEqual(final); expect(useReviewStore.getState().selectedPly).toBe(0);
});
test("superseded loads and selections abort and cannot replace current state", async () => {
  let resolve!: (value: Review) => void, staleSignal: AbortSignal | undefined;
  mocks.push(spyOn(reviewApi, "get").mockImplementationOnce((_, signal) => { staleSignal = signal; return new Promise(r => { resolve = r; }); }).mockResolvedValue({ ...empty, id: "new", status: "done" }), spyOn(reviewApi, "game").mockResolvedValue(game), spyOn(api, "position").mockResolvedValue(Position.fromStrictFen(START_FEN).view()));
  const stale = useReviewStore.getState().load("old"); await useReviewStore.getState().load("new"); expect(staleSignal!.aborted).toBe(true); resolve(empty); await stale;
  expect(useReviewStore.getState().review!.id).toBe("new");
  let finish!: (value: ReturnType<Position["view"]>) => void, oldSignal: AbortSignal | undefined;
  const mock = spyOn(api, "position").mockImplementationOnce((_, signal) => { oldSignal = signal; return new Promise(r => { finish = r; }); }).mockResolvedValue(Position.fromStrictFen(game.plies[1]!.fenAfter).view()); mocks.push(mock);
  const previous = useReviewStore.getState().select(1); await useReviewStore.getState().select(2); expect(oldSignal!.aborted).toBe(true); finish(Position.fromStrictFen(game.plies[0]!.fenAfter).view()); await previous;
  expect(useReviewStore.getState().selectedPly).toBe(2);
});
test("review SSE parses contracts, errors and truncated streams", async () => {
  const final = { ...empty, status: "done" as const };
  const mock = spyOn(globalThis, "fetch").mockResolvedValue(new Response(`event: progress\ndata: {"done":0,"total":2}\n\nevent: done\ndata: ${JSON.stringify(final)}\n\n`)); mocks.push(mock);
  const events = []; for await (const event of reviewStream("r", new AbortController().signal)) events.push(event);
  expect(events.map(e => e.event)).toEqual(["progress", "done"]); expect(events[1]!.data).toEqual(reviewSchema.parse(final));
  mock.mockResolvedValueOnce(new Response(""));
  await expect((async () => { for await (const _ of reviewStream("r", new AbortController().signal)) {} })()).rejects.toThrow("ended before");
  mock.mockResolvedValueOnce(new Response('event: error\ndata: {"error":{"message":"Engine offline"}}\n\n'));
  await expect((async () => { for await (const _ of reviewStream("r", new AbortController().signal)) {} })()).rejects.toThrow("Engine offline");
});

test("FEN entry detects pasted PGN and move lists without redirecting FEN inputs", () => {
  for (const input of ['[Event "Game"]', '1.e4 e5 *', '1. e4 e5', '12... Nf6 *', 'e4 e5 Nf3']) expect(isPgnInput(input)).toBe(true);
  for (const input of [START_FEN, "startpos", "https://lichess.org/analysis/standard/8", "4k3/8/8/8/8/8/8/4K3"]) expect(isPgnInput(input)).toBe(false);
  useReviewStore.getState().openPgn("1. e4 e5 *"); expect(useReviewStore.getState().importOpen).toBe(true); expect(useReviewStore.getState().pgnDraft).toBe("1. e4 e5 *"); useReviewStore.getState().closeImport();
});

test("Review keeps result and explanation ahead of the remaining-space move list", () => {
  const plies = [ply(0), ply(1)];
  useReviewStore.setState({ game, view: Position.fromStrictFen(game.plies[0]!.fenAfter).view(), selectedPly: 1, review: { ...empty, status: "done", plies } });
  const html = renderToStaticMarkup(<ReviewPage id="r" />);
  const result = html.indexOf('aria-label="Move result"'), explanation = html.indexOf('aria-label="Position explanation"'), moves = html.indexOf('aria-label="Game moves"');
  expect(result).toBeGreaterThan(0); expect(explanation).toBeGreaterThan(result); expect(moves).toBeGreaterThan(explanation);
  expect(html).toContain('class="button-row review-actions"');
  expect(html).toContain('aria-label="Critical moments"');
  expect(html).not.toContain('aria-label="Review progress"');
});
