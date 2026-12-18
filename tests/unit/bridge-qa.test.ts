import { describe, expect, test } from "bun:test";
import { extractCheck, makeRow, rng, selfCheck, SPECIAL_TOKENS, STAGE_TASKS, type Task } from "../../finetune/bridge/qa";
import { score } from "../../finetune/bridge/score";

const START = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1";
// Scholar's mate: black is checkmated.
const MATE = "r1bqkb1r/pppp1Qpp/2n2n2/4p3/2B1P3/8/PPPP1PPP/RNB1K1NR b KQkq - 0 4";
// Black to move, in check from the bishop on b5.
const CHECK = "rnbqkbnr/ppp2ppp/3p4/1B2p3/4P3/8/PPPP1PPP/RNBQK1NR b KQkq - 1 3";

const row = (task: Task, fen: string, moves: string[] = [], seed = 1) =>
  makeRow(moves.length ? (STAGE_TASKS["static-current"].includes(task) ? "static-future" : "dynamic-future") : (STAGE_TASKS["static-current"].includes(task) ? "static-current" : "dynamic-current"),
    task, fen, moves, rng(seed), "p", "id")!;

describe("bridge QA", () => {
  test("77 new tokens: 64 squares, 12 pieces, empty", () => {
    expect(SPECIAL_TOKENS).toHaveLength(77);
    expect(SPECIAL_TOKENS).toContain("<e4>");
    expect(SPECIAL_TOKENS).toContain("<bK>");
  });

  test("static answers on the start position", () => {
    expect(row("material", START).check).toBe("white 39, black 39");
    expect(row("piece_counts", START).check).toBe("white: <wP>8 <wN>2 <wB>2 <wR>2 <wQ>1 <wK>1; black: <bP>8 <bN>2 <bB>2 <bR>2 <bQ>1 <bK>1");
    for (let seed = 1; seed < 20; seed++) {
      const r = row("file", START, [], seed);
      expect(r.check).toMatch(/^<w.><.1> <wP><.2> <bP><.7> <b.><.8>$/);
    }
  });

  test("dynamic answers", () => {
    expect(row("captures", START).check).toBe("none");
    expect(row("checkmate", MATE).check).toBe("yes");
    expect(row("checkmate", CHECK).check).toBe("no check");
    const esc = row("check_escapes", CHECK);
    // Blocks on c6/d7 and Ke7 is the only king move.
    expect(esc.check).toContain("king: <bK><e8><e7>");
    expect(esc.check).toContain("<bN><b8><c6>");
    expect(esc.check).toContain("<bP><c7><c6>");
    expect(esc.check.startsWith("capture: none;")).toBe(true);
  });

  test("future questions are about the reached position, with Lichess numbering", () => {
    const r = row("piece_on_square", START, ["e4", "e5", "Nf3"]);
    expect(r.prompt).toContain("moves: 1. e4 e5 2. Nf3");
    expect(r.prompt.startsWith("turn: white\n")).toBe(true);
    expect(r.fen).toBe(START);
    const caps = row("captures", START, ["e4", "d5"]);
    expect(caps.check).toBe("<wP><e4><d5>");
  });

  test("every task's answer round-trips through the scorer", () => {
    for (const fen of [START, MATE, CHECK]) for (const stage of ["static-current", "dynamic-current"] as const)
      for (const task of STAGE_TASKS[stage]) for (let seed = 1; seed < 6; seed++) {
        const r = makeRow(stage, task, fen, [], rng(seed), "p", "id");
        if (r) expect(selfCheck(r)).toBe(true);
      }
  });

  test("scorer: exact checks, order-insensitive move lists", () => {
    expect(extractCheck("captures", "white can capture with <wQ><d2><e2> and <wQ><d2><b2>.")).toBe("<wQ><d2><b2> <wQ><d2><e2>");
    const s = score([
      { id: "1", stage: "dynamic-current", task: "captures", check: "<wQ><d2><b2> <wQ><d2><e2>", output: "white can capture with <wQ><d2><e2> and <wQ><d2><b2>." },
      { id: "2", stage: "dynamic-current", task: "checkmate", check: "yes", output: "No: black is not in check." },
    ]);
    expect(s.stages["dynamic-current"]).toEqual({ pass: 1, total: 2, accuracy: 50 });
  });
});
