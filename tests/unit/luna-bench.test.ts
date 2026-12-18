import { expect, test } from "bun:test";
import { renderInsightPrompt, type InsightFeatures } from "../../server/insights/features";
import { analyseFromFeatures, buildCases, caseSetHash, SIZES } from "../../finetune/insights/bench/cases";
import { compare, score, scoreLines, summarize, type Result } from "../../finetune/insights/bench/score";
import type { InsightExample } from "../../finetune/insights/generate";

// Real Stockfish 19 + Maia-1500 features for Lichess puzzle 0Gew6 (CC0); Black to move, Nh3+ forks.
const fork = await Bun.file(new URL("../fixtures/insights/endgame-fork.json", import.meta.url)).json() as InsightFeatures;
const GOLD = "Nh3+ is the only good move: the knight checks the king on f4 and also attacks the rook on g1, so after Ke5 Black takes with Nxg1 and wins the exchange. Ne6+ keeps a small edge but gives the rook time. Nh7 is a mistake that lets White's king and rook become active.";
const row = (id: string, phase = "endgame"): InsightExample => ({ id, split: "test", family: fork.fen, fen: fork.fen, puzzleId: id, phase, rating: 1500, themes: [], chatFormat: "gemma4", targetSource: "teacher", teacherModel: "t", attempts: 1,
  messages: [...renderInsightPrompt(fork), { role: "assistant", content: GOLD }], features: { ...fork, phase: phase as InsightFeatures["phase"] } });
const rows = ["a", "b", "c", "d", "e", "f"].map((id, i) => row(id, ["opening", "middlegame", "endgame"][i % 3]));

test("cases are deterministic and the case-set hash pins them", () => {
  const one = buildCases(rows, SIZES.quick), two = buildCases([...rows].reverse(), SIZES.quick);
  expect(one.map(c => c.id)).toEqual(two.map(c => c.id));
  expect(caseSetHash(one)).toBe(caseSetHash(two));
  expect(caseSetHash(buildCases(rows.slice(1), SIZES.quick))).not.toBe(caseSetHash(one));
  expect(new Set(one.map(c => c.suite))).toEqual(new Set(["insight", "lines", "followup", "tools"]));
});

test("line probes know whose move is whose from the side to move", () => {
  const lines = buildCases(rows, SIZES.full, ["lines"]);
  const black = lines.find(c => c.kind === "list-black"), white = lines.find(c => c.kind === "list-white");
  // Black to move at move 29: one turn field, then the line as Lichess writes it.
  expect(black?.messages[1]!.content).toContain("turn: black\nEngine line: 29... Nh3+ 30. Ke5 Nxg1 31. f4 Nh3 32. f5 Ke7 33. b3");
  expect(scoreLines("29... Nh3+ 30... Nxg1 31... Nh3 32... Ke7", ["Nh3", "Nxg1", "Nh3", "Ke7"])).toBe(true);
  if (black) expect(black.want).toEqual(["Nh3", "Nxg1", "Nh3", "Ke7"]);
  if (white) expect(white.want).toEqual(["Ke5", "f4", "f5", "b3"]);
  expect(scoreLines("Ke5, f4, f5, b3", ["Ke5", "f4", "f5", "b3"])).toBe(true);
  expect(scoreLines("1. Ke5 2. f4 3. f5 4. b3", ["Ke5", "f4", "f5", "b3"])).toBe(true);
  expect(scoreLines("Ke5, Nxg1, f4", ["Ke5", "f4", "f5", "b3"])).toBe(false);
  expect(scoreLines("Black", ["Black"])).toBe(true);
  expect(scoreLines("White, then Black", ["Black"])).toBe(false);
});

test("the frozen analyse tool answers from the brief's depth-18 lines, paired by side", () => {
  // The same shape and paired format the app's engine-backed tool returns (server/insights/tools.ts).
  expect(analyseFromFeatures(fork, ["Ne6+"])).toEqual({ turn: "white", played: expect.stringMatching(/^\d+\.\.\. Ne6\+$/), assessment: expect.any(String), lines: [{ moves: expect.stringMatching(/^\d+\. Ke3 Ng5 \d+\. Rh1 Ke7 \d+\. f4 Nf7 \d+\. f5$/), assessment: expect.any(String) }] });
  expect(analyseFromFeatures(fork, ["Ne6", "Ke3"])).toMatchObject({ turn: "black", played: expect.stringMatching(/^\d+\.\.\. Ne6\+ \d+\. Ke3$/), lines: [{ moves: expect.stringMatching(/^\d+\.\.\. Ng5 \d+\. Rh1 Ke7/) }] });
  expect(analyseFromFeatures(fork, ["Kd6"])).toHaveProperty("error");
  expect(analyseFromFeatures(fork, "Ne6")).toHaveProperty("error");
});

test("tool cases pass only when Luna asks about the right move and gives the engine's reply", () => {
  const c = buildCases(rows, SIZES.full, ["tools"])[0]!;
  const reply = c.want[0]!, good = `After ${c.ask} White answers ${reply}, and Black keeps only a small edge. Nh3+ is stronger.`;
  expect(score(c, { text: good, calls: [{ moves: [c.ask] }], elapsedMs: 1 }).checks).toMatchObject({ calledTool: true, rightMove: true, answered: true });
  const noTool = score(c, { text: good, calls: [], elapsedMs: 1 });
  expect(noTool.pass).toBe(false);
  expect(noTool.reasons).toContain("never called analyse");
  expect(score(c, { text: GOLD, calls: [{ moves: [c.ask] }], elapsedMs: 1 }).checks.notRepeated).toBe(false);
});

test("the insight suite is the dataset checker on the trained prompt", () => {
  const c = buildCases(rows, SIZES.full, ["insight"])[0]!;
  expect(c.messages.map(m => m.role)).toEqual(["system", "user"]);
  expect(score(c, { text: GOLD, calls: [], elapsedMs: 1 }).pass).toBe(true);
  expect(score(c, { text: "Stockfish likes Kd6.", calls: [], elapsedMs: 1 }).pass).toBe(false);
});

test("the verdict compares case by case and flags any suite that drops", () => {
  const r = (id: string, suite: Result["suite"], pass: boolean): Result => ({ id, suite, kind: "k", phase: "p", pass, checks: {}, reasons: [], text: "", elapsedMs: 1 });
  const before = [r("1", "insight", true), r("2", "insight", false), r("3", "lines", true), r("4", "lines", true)];
  const better = [r("1", "insight", true), r("2", "insight", true), r("3", "lines", true), r("4", "lines", true)];
  const worse = [r("1", "insight", true), r("2", "insight", true), r("3", "lines", false), r("4", "lines", true)];
  const cmp = (now: Result[]) => compare(summarize(now), now, summarize(before), before);
  expect(cmp(better)).toMatchObject({ verdict: "improved", suites: { insight: { fixed: 1, broken: 0 } } });
  expect(cmp(worse)).toMatchObject({ verdict: "regressed", suites: { lines: { broken: 1 } } });
  expect(cmp(before).verdict).toBe("no clear change");
});
