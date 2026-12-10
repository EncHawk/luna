import { afterEach, expect, spyOn, test } from "bun:test";
import { renderToStaticMarkup } from "react-dom/server";
import { START_FEN } from "../../shared/constants";
import type { GuessResult, SocraticRound } from "../../shared/types";
import { Position } from "../../server/chess/position";
import { SocraticPanel } from "../../web/components/SocraticPanel";
import { NarrationPanel } from "../../web/components/NarrationPanel";
import { useSocraticStore } from "../../web/state/socratic";
import { useSettingsStore } from "../../web/state/settings";
import { socraticApi } from "../../web/api/socratic";
const settingsState = useSettingsStore.getState();
const mocks: { mockRestore(): void }[] = [];
afterEach(() => { useSettingsStore.setState(settingsState); useSocraticStore.getState().stop(); for (const m of mocks.splice(0)) m.mockRestore(); });
const round: SocraticRound = { handleId: crypto.randomUUID(), position: Position.fromStrictFen(START_FEN).view(), hintsUsed: 0, scoreCap: 100 };
const result: GuessResult = { rank: 1, loss: 0, classification: "best", accuracy: 100, score: 70, hintsUsed: 2, scoreCap: 70, accepted: true,
  move: round.position.legalMoves[0]!, bestMove: round.position.legalMoves[0]!, lines: [], explainRequest: { fen: START_FEN, type: "why_best", level: "beginner" } };
async function start() { mocks.push(spyOn(socraticApi, "start").mockResolvedValue(round)); await useSocraticStore.getState().start({ source: "board", fen: START_FEN }); }
const render = () => renderToStaticMarkup(<SocraticPanel state={useSocraticStore.getState()} />);
test("asking withholds answers, displays three hint caps and has an explicit confirm", async () => {
  await start(); const html = render();
  for (const text of ["Hint 1: Theme", "cap 90", "Hint 2: Piece", "cap 70", "Hint 3: Destination file", "cap 50", "Confirm guess"]) expect(html).toContain(text);
  expect(html).not.toContain("Best move:"); expect(html).not.toContain("Best line:"); expect(html).not.toContain("Your result");
  expect(renderToStaticMarkup(<NarrationPanel fen={START_FEN} disabled={false} onHighlight={() => {}} socratic={{ handleId: round.handleId }} />)).toContain("Explain reveal");
});
test("only legal choices can be confirmed and the first confirmation locks selection during failure/retry", async () => {
  await start(); useSocraticStore.getState().choose("e2e5"); expect(useSocraticStore.getState().guess).toBeNull();
  useSocraticStore.getState().choose(result.move.uci);
  const guess = spyOn(socraticApi, "guess").mockRejectedValueOnce(new Error("fixture timeout")); mocks.push(guess);
  await useSocraticStore.getState().confirm(); expect(useSocraticStore.getState().confirmed).toBe(true);
  useSocraticStore.getState().choose("e2e4"); expect(useSocraticStore.getState().guess).toBe(result.move.uci);
  expect(render()).toContain("Retry scoring");
  guess.mockResolvedValueOnce(result); await useSocraticStore.getState().confirm();
  expect(useSocraticStore.getState().status).toBe("revealed"); expect(render()).toContain("70/100"); expect(render()).toContain("Best move:");
  expect(guess.mock.calls[1]![1]).toBe(result.move.uci);
});
test("hints advance from the server level and failed hints preserve the previous cap", async () => {
  await start(); const hint = spyOn(socraticApi, "hint"); mocks.push(hint);
  useSettingsStore.setState({ loaded: false });
  hint.mockRejectedValueOnce(new Error("engine offline")); await useSocraticStore.getState().hint();
  expect(useSocraticStore.getState().hints).toHaveLength(0); expect(render()).toContain("Score cap 100");
  expect(hint.mock.calls[0]![2]).toBeUndefined();
  useSettingsStore.setState({ loaded: true, settings: { ...settingsState.settings, defaultLevel: "advanced" } });
  hint.mockResolvedValueOnce({ level: 2, text: "Consider the piece on a2.", highlight: ["a2"], scoreCap: 70, claims: [{ type: "origin", square: "a2", status: "verified" }] });
  await useSocraticStore.getState().hint(); expect(render()).toContain("Score cap 70");
  expect(hint.mock.calls[1]![2]).toBe("advanced");
  hint.mockResolvedValueOnce({ level: 3, text: "Consider the a-file.", highlight: [], scoreCap: 50, claims: [{ type: "destination_file", file: "a", status: "verified" }] });
  await useSocraticStore.getState().hint(); await useSocraticStore.getState().hint(); expect(hint).toHaveBeenCalledTimes(3);
});
test("navigation cancels in-flight hints and ignores late results", async () => {
  await start(); let finish!: (hint: Awaited<ReturnType<typeof socraticApi.hint>>) => void, signal: AbortSignal | undefined;
  mocks.push(spyOn(socraticApi, "hint").mockImplementation((_, current) => { signal = current; return new Promise(resolve => { finish = resolve; }); }));
  const pending = useSocraticStore.getState().hint(); useSocraticStore.getState().stop(); expect(signal?.aborted).toBe(true);
  finish({ level: 1, text: "Look for a check.", highlight: [], scoreCap: 90, claims: [{ type: "theme", theme: "check", status: "verified" }] }); await pending;
  expect(useSocraticStore.getState().status).toBe("idle"); expect(useSocraticStore.getState().hints).toHaveLength(0);
});
test("superseded starts and scoring responses cannot replace a new round", async () => {
  await start(); let finishStart!: (r: SocraticRound) => void;
  const mock = spyOn(socraticApi, "start").mockImplementationOnce(() => new Promise(resolve => { finishStart = resolve; })); mocks.push(mock);
  const old = useSocraticStore.getState().start({ source: "board", fen: START_FEN });
  const next = { ...round, handleId: crypto.randomUUID() }; mock.mockResolvedValueOnce(next);
  await useSocraticStore.getState().start({ source: "board", fen: START_FEN }); finishStart(round); await old;
  expect(useSocraticStore.getState().round?.handleId).toBe(next.handleId);
  let finishGuess!: (r: GuessResult) => void;
  mocks.push(spyOn(socraticApi, "guess").mockImplementation(() => new Promise(resolve => { finishGuess = resolve; })));
  useSocraticStore.getState().choose(result.move.uci); const pending = useSocraticStore.getState().confirm(); useSocraticStore.getState().stop();
  finishGuess(result); await pending; expect(useSocraticStore.getState().result).toBeNull(); expect(useSocraticStore.getState().status).toBe("idle");
});
