import { afterEach, expect, spyOn, test } from "bun:test";
import { api } from "../../web/api/client";
import { useStore } from "../../web/state/store";
import { Position } from "../../server/chess/position";
import { START_FEN } from "../../shared/constants";
import type { PositionView } from "../../shared/types";

const mocks: { mockRestore: () => void }[] = [];
afterEach(() => { for (const mock of mocks.splice(0)) mock.mockRestore(); });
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
