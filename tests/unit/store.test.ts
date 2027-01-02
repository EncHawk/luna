import { afterEach, expect, spyOn, test } from "bun:test";
import { api } from "../../web/api/client";
import { useStore } from "../../web/state/store";
import { streams } from "../../web/api/stream";
import { carryLine, forgetAnalyses, mergeAnalysis } from "../../web/state/analysisMemory";
import { Position } from "../../server/chess/position";
import { START_FEN } from "../../shared/constants";
import type { PositionView, Score } from "../../shared/types";

const mocks: { mockRestore: () => void }[] = [];
afterEach(() => { forgetAnalyses(); for (const mock of mocks.splice(0)) mock.mockRestore(); });
function backend() {
  const mock = spyOn(api, "position").mockImplementation(async ({ fen, moves }) => {
    let pos = Position.fromStrictFen(fen);
    const history = (moves ?? []).map(uci => {
      const san = pos.legalMoves().find(m => m.uci === uci)!.san;
      pos = pos.play(uci); return { uci, san, fen: pos.fen() };
    });
    return { ...pos.view(), history };
  });
  mocks.push(mock);
  return mock;
}

test("history navigation and playing from the middle truncate future moves", async () => {
  backend();
  const state = useStore.getState();
  await state.reset();
  await state.playMove("e2e4"); await state.playMove("e7e5"); await state.playMove("g1f3");
  await state.goTo(1);
  expect(useStore.getState().cursor).toBe(1);
  expect(useStore.getState().history).toHaveLength(3);
  await state.playMove("c7c5");
  expect(useStore.getState().history.map(m => m.san)).toEqual(["e4", "c5"]);
  expect(useStore.getState().cursor).toBe(2);
  expect(useStore.getState().view?.fen).toBe(Position.fromFen(START_FEN).play("e2e4").play("c7c5").fen());
});

test("an API failure preserves the rendered board and history", async () => {
  const mock = backend(); await useStore.getState().reset();
  const before = useStore.getState().view;
  mock.mockRejectedValue(new Error("Connection lost"));
  await useStore.getState().playMove("e2e4");
  expect(useStore.getState().view).toBe(before);
  expect(useStore.getState().history).toEqual([]);
  expect(useStore.getState().error).toBe("Connection lost");
  expect(useStore.getState().loading).toBe(false);
});

test("a superseded request is aborted and cannot replace a newer position", async () => {
  let finish!: (view: PositionView) => void;
  let oldSignal: AbortSignal | undefined;
  const start = Position.fromFen(START_FEN).view();
  mocks.push(spyOn(api, "position").mockImplementationOnce((_, signal) => {
    oldSignal = signal;
    return new Promise(resolve => { finish = resolve; });
  }).mockResolvedValue(start));
  const old = useStore.getState().reset();
  await useStore.getState().reset();
  finish(Position.fromFen(START_FEN).play("e2e4").view());
  await old;
  expect(oldSignal?.aborted).toBe(true);
  expect(useStore.getState().view?.fen).toBe(START_FEN);
});

test("forward at the end of the line plays the best move for the side to move, once the search is deep enough", async () => {
  backend();
  const wait = async (until: () => boolean) => { for (let i = 0; i < 100 && !until(); i++) await Bun.sleep(5); expect(until()).toBe(true); };
  const at = () => useStore.getState();
  const searched = (uci: string, depth: number, status: "loading" | "done") => useStore.setState({ analysis: { ...at().analysis, fen: at().view!.fen, status, depth, lines: [{ rank: 1, pvUci: [uci] }] as never } });
  const search = spyOn(streams, "analysis").mockImplementation(async function* () {} as never); mocks.push(search);
  at().setAnalysisEnabled(true); await at().reset();

  searched("d2d4", 4, "loading"); await at().forward();
  expect(at().cursor).toBe(0); expect(at().wantsBest).toBe(true); // too shallow: waits
  searched("e2e4", 12, "loading"); await wait(() => at().cursor === 1 && !at().loading);
  expect(at().history.map(m => m.san)).toEqual(["e4"]); expect(at().wantsBest).toBe(false);

  searched("c7c5", 18, "done"); await at().forward(); await wait(() => at().cursor === 2 && !at().loading); // Black's turn, at once
  expect(at().history.map(m => m.san)).toEqual(["e4", "c5"]);

  await at().goTo(1); searched("e7e5", 18, "done"); await at().forward();
  expect(at().history.map(m => m.san)).toEqual(["e4", "c5"]); expect(at().cursor).toBe(2); // a known move is followed

  searched("g1f3", 3, "loading"); await at().forward(); await at().step(-1); // going back drops the waiting move
  expect(at().wantsBest).toBe(false); await at().goTo(2); searched("g1f3", 18, "done"); await Bun.sleep(20);
  expect(at().cursor).toBe(2);

  at().setAnalysisEnabled(false); await at().forward(); await Bun.sleep(20);
  expect(at().cursor).toBe(2); expect(at().wantsBest).toBe(false);
  at().setAnalysisEnabled(true); at().stopAnalysis(); await at().reset();
});

const lineOf = (fen: string, ucis: string[], depth: number, score: Score = { cp: 30, mate: null, winPct: 53 }, rank = 1) => {
  let pos = Position.fromStrictFen(fen); const start = pos;
  const pvSan = ucis.map(uci => { const san = pos.legalMoves().find(m => m.uci === uci)!.san; pos = pos.play(uci); return san; });
  return { rank, move: start.legalMoves().find(m => m.uci === ucis[0])!, score, depth, pvUci: ucis, pvSan };
};
test("a move never restarts the engine display from nothing: known positions resume and the played line carries over", async () => {
  backend(); const at = () => useStore.getState(), searched: string[] = [];
  const hold = Promise.withResolvers<void>();
  mocks.push(spyOn(streams, "analysis").mockImplementation(async function* (fen: string) {
    searched.push(fen);
    if (fen === START_FEN) { // cut short at depth 15 by the next move
      yield { depth: 15, lines: [lineOf(fen, ["e2e4", "e7e5", "g1f3"], 15), lineOf(fen, ["d2d4", "d7d5"], 15, undefined, 2)], nps: 1, elapsedMs: 1 };
      await hold.promise;
    } else yield { depth: 7, lines: [lineOf(fen, ["c7c5"], 7), lineOf(fen, ["e7e5"], 7, undefined, 2)], nps: 5, elapsedMs: 1 };
    await hold.promise;
  } as never));
  at().setAnalysisEnabled(true); await at().reset(); at().startAnalysis(); await Bun.sleep(300);
  expect(at().analysis.depth).toBe(15);
  await at().playMove("e2e4"); at().startAnalysis();
  expect(at().analysis).toMatchObject({ status: "loading", depth: 14, score: { cp: 30 } }); // before any search
  expect(at().analysis.lines.map(l => l.pvSan)).toEqual([["e5", "Nf3"]]);
  await Bun.sleep(300); // depth 7 arrives: the deeper line stays, the missing one is added
  expect(at().analysis.depth).toBe(14); expect(at().analysis.nps).toBe(5);
  expect(at().analysis.lines.map(l => [l.rank, l.move.san, l.depth])).toEqual([[1, "e5", 14], [2, "c5", 7]]);
  await at().goTo(0); at().startAnalysis();
  expect(at().analysis).toMatchObject({ status: "loading", depth: 15 }); // the unfinished search is still there
  hold.resolve(); at().stopAnalysis(); await at().reset();
});
test("a finished position is not searched again; carried mates count down for the side giving them", async () => {
  backend(); const at = () => useStore.getState(); let calls = 0;
  mocks.push(spyOn(streams, "analysis").mockImplementation(async function* (fen: string) { calls++; yield { fen, depth: 30, multipv: 5, engine: "x", terminal: null, winner: null, score: { cp: 30, mate: null, winPct: 53 }, lines: [lineOf(fen, ["e2e4"], 30)], evidence: null }; } as never));
  await at().reset(); at().startAnalysis(); await Bun.sleep(300); expect(at().analysis.status).toBe("done");
  at().startAnalysis(); expect(at().analysis).toMatchObject({ status: "done", depth: 30 }); await Bun.sleep(300); expect(calls).toBe(1);
  at().stopAnalysis(); await at().reset();

  const fen = "6k1/5ppp/8/8/8/8/5PPP/3RR1K1 w - - 0 1", mate: Score = { cp: null, mate: 2, winPct: 100 };
  const parent = { depth: 10, multipv: 1, score: mate, lines: [lineOf(fen, ["e1e8"], 10, mate)] };
  expect(carryLine(parent as never, "e1e8", Position.fromStrictFen(fen).play("e1e8").view())).toBeNull(); // nothing left to show
  const e4 = Position.fromStrictFen(START_FEN).play("e2e4").view(), known = { depth: 10, multipv: 1, score: mate, lines: [lineOf(START_FEN, ["e2e4", "e7e5"], 10, mate)] };
  expect(carryLine(known as never, "e2e4", e4)?.score?.mate).toBe(1); // White moved and is mating
  const losing = { ...known, lines: [lineOf(START_FEN, ["e2e4", "e7e5"], 10, { cp: null, mate: -2, winPct: 0 })] };
  expect(carryLine(losing as never, "e2e4", e4)?.score?.mate).toBe(-2); // White moved but is being mated
  expect(mergeAnalysis(known as never, { depth: 11, score: null, lines: [] }, 3).depth).toBe(11);
});
