import { describe, expect, test } from "bun:test";
import { checkInsight } from "../../finetune/insights/check";
import { scoreInsights } from "../../finetune/insights/evaluate";
import { assessment, numbered, renderInsightPrompt, type InsightFeatures } from "../../finetune/insights/features";
import { parsePuzzleCsv, puzzlePosition, sampleByTheme, samplePuzzles } from "../../finetune/insights/puzzles";

// Real Stockfish 19 + Maia-1500 features for Lichess puzzle 0Gew6 (CC0), frozen as a fixture.
const fork = await Bun.file(new URL("../fixtures/insights/endgame-fork.json", import.meta.url)).json() as InsightFeatures;

const HEADER = "PuzzleId,FEN,Moves,Rating,RatingDeviation,Popularity,NbPlays,Themes,GameUrl,OpeningTags";
const ROWS = [
  "00008,r6k/pp2r2p/4Rp1Q/3p4/8/1N1P2R1/PqP2bPP/7K b - - 0 24,f2g3 e6e7 b2b1 b3c1 b1c1 h6c1,1866,76,95,10675,crushing hangingPiece long middlegame,https://lichess.org/x,",
  "0000D,5rk1/1p3ppp/pq3b2/8/8/1P1Q1N2/P4PPP/3R2K1 w - - 2 27,d3d6 f8d8 d6d8 f6d8,1460,75,96,37953,advantage endgame short,https://lichess.org/y,",
  "0009B,r2qr1k1/b1p2ppp/pp4n1/P1P1p3/4P1n1/B2P2Pb/3NBP1P/RN1QR1K1 b - - 1 16,b6c5 e2g4 h3g4 d1g4,1500,74,90,600,advantage middlegame short,https://lichess.org/z,",
  "BADROW,not a fen,e2e4,1500,74,90,600,opening",
  "00TRUNC,8/8/8/8/8/8/8/8 w - - 0 1,e2e4 e7e5,15",
];
const csv = [HEADER, ...ROWS].join("\n");

describe("puzzles", () => {
  test("parses rows, keeps the phase theme and skips malformed or truncated rows", () => {
    const { puzzles, skipped } = parsePuzzleCsv(csv);
    expect(puzzles.map(p => [p.id, p.phase])).toEqual([["00008", "middlegame"], ["0000D", "endgame"], ["0009B", "middlegame"]]);
    expect(skipped).toBe(2);
    expect(() => parsePuzzleCsv("id,fen\n1,2")).toThrow("Not a Lichess puzzle CSV");
  });
  test("the learner's position is after the opponent's setup move; the answer stays metadata", () => {
    const p = puzzlePosition(parsePuzzleCsv(csv).puzzles[1]!)!;
    expect(p.lastMove).toEqual({ fenBefore: "5rk1/1p3ppp/pq3b2/8/8/1P1Q1N2/P4PPP/3R2K1 w - - 2 27", uci: "d3d6" });
    expect(p.fen.split(" ")[1]).toBe("b");
    expect(p.solution).toEqual(["f8d8", "d6d8", "f6d8"]);
  });
  test("sampling is deterministic and stratified, and refuses to under-fill a phase", () => {
    const { puzzles } = parsePuzzleCsv(csv);
    const options = { perPhase: 1, seed: "s", minPopularity: 0, minPlays: 0 };
    expect(() => samplePuzzles(puzzles, options)).toThrow("usable opening puzzles");
    const middlegames = puzzles.filter(p => p.phase === "middlegame");
    const opening = { ...middlegames[0]!, id: "OPEN1", phase: "opening" as const };
    const pick = () => samplePuzzles([...puzzles, opening], options).map(p => p.puzzle.id);
    expect(pick()).toEqual(pick());
    expect(pick()).toHaveLength(3);
    expect(samplePuzzles([...puzzles, opening], { ...options, minPlays: 1000 }).length).toBeLessThan(3 + 1);
  });
});

describe("prompt", () => {
  test("numbers moves from the side to move and words the assessment coarsely", () => {
    expect(numbered(["Nh3+", "Ke5", "Nxg1"], "b", 29)).toBe("29... Nh3+ 30. Ke5 Nxg1");
    expect(numbered(["e4", "e5", "Nf3"], "w", 1)).toBe("1. e4 e5 2. Nf3");
    expect(assessment({ cp: 0, mate: null, winPct: 50 })).toBe("the position is roughly equal");
    expect(assessment({ cp: -600, mate: null, winPct: 4 })).toBe("Black is winning");
    expect(assessment({ cp: null, mate: -3, winPct: 0 })).toBe("Black has a forced mate in 3");
  });
  test("carries engine and human facts but never the puzzle themes or solution", () => {
    const [system, user] = renderInsightPrompt(fork);
    expect(system!.content.startsWith("insights.v1\n")).toBe(true);
    expect(user!.content).toContain("Main line: 29... Nh3+ 30. Ke5 Nxg1");
    expect(user!.content).toContain("Nh3+ (52%)");
    // Puzzle themes and the answer are labels the app never has at runtime: plant sentinels.
    const planted = renderInsightPrompt({ ...fork, themes: ["SENTINELTHEME"], solution: ["SENTINELMOVE"], puzzleId: "SENTINELID" }).map(m => m.content).join("\n");
    expect(planted).not.toMatch(/SENTINEL/);
    expect(user!.content).not.toMatch(/\d+\.\d+ win-percentage/);
  });
});

describe("checker", () => {
  const good = "Black's knight on g5 is attacked by the white king, but Nh3+ turns defence into attack: the check forks the king on f4 and the rook on g1. "
    + "After Ke5 Nxg1 Black has won the rook and is winning the ending. Most players at this level find Nh3+ here. "
    + "The tempting Ne6+ also gives check, but it leaves the knight loose and White is winning after it. Before retreating an attacked piece, look for a check that also hits something.";
  test("accepts grounded prose", () => {
    expect(checkInsight(good, fork)).toEqual({ ok: true, reasons: [], words: expect.any(Number) });
  });
  const bad: [string, string, RegExp][] = [
    ["invented move", good.replace("Ke5 Nxg1", "Ke5 Kd6"), /move Kd6/],
    ["tooling", good + " Stockfish agrees.", /tooling/],
    ["percentage", good.replace("Most players", "52% of players"), /percentage/],
    ["eval number", good + " It is -6.0 now.", /numeric evaluation/],
    ["wrong side", good.replace("Black has won the rook and is winning", "White is winning"), /says White is winning/],
    ["no best move", "Black is winning this ending. ".repeat(10), /best move Nh3\+/],
    ["mate", good.replace("is winning the ending", "will soon mate"), /mate without/],
    ["misplaced piece", good.replace("knight on g5", "knight on e4"), /no knight is on e4/],
    ["unknown square", good + " Watch the h8 corner.", /square h8/],
    ["hard to find", good.replace("Most players at this level find Nh3+ here.", "Nh3+ is hard to find."), /hard to find/],
    ["wrong popular move", good.replace("Most players at this level find Nh3+ here.", "Most players choose Ne6+."), /most popular/],
    ["markdown", `- ${good}`, /list or heading/],
    ["move numbers", good.replace("After Ke5 Nxg1", "After 30. Ke5 Nxg1"), /move numbers/],
    ["too short", "Nh3+ wins.", /length/],
  ];
  for (const [name, text, reason] of bad) test(`rejects ${name}`, () => {
    const result = checkInsight(text, fork);
    expect(result.ok).toBe(false);
    expect(result.reasons.join("; ")).toMatch(reason);
  });
});

describe("evaluate", () => {
  test("scores student generations with the same checker and refuses unknown ids", () => {
    const row = { id: "r1", split: "test" as const, family: "f", fen: fork.fen, puzzleId: fork.puzzleId, phase: fork.phase, rating: fork.rating, themes: fork.themes,
      chatFormat: "gemma4" as const, targetSource: "teacher" as const, teacherModel: "claude-sonnet-5-5", attempts: 1, messages: [], features: fork };
    const text = "Nh3+ forks the king on f4 and the rook on g1, so after Ke5 Nxg1 Black has won the rook and is winning the ending. Most players at this level find Nh3+ here. The tempting Ne6+ also gives check, but the knight stays loose and White is winning after it. Before retreating an attacked piece, look for a check that hits something else.";
    const report = scoreInsights([row], [{ id: "r1", text, elapsedMs: 900 }]);
    expect(report.acceptedPct).toBe(100);
    expect(report.byPhase.endgame).toEqual({ rows: 1, acceptedPct: 100 });
    expect(scoreInsights([row], [{ id: "r1", text: text + " Stockfish agrees.", elapsedMs: 1 }]).acceptedPct).toBe(0);
    expect(() => scoreInsights([row], [{ id: "nope", text, elapsedMs: 1 }])).toThrow("unknown rows");
  });
});

test("a bare pawn push counts as naming the best move", () => {
  const pawn: InsightFeatures = { ...fork, lines: [{ ...fork.lines[0]!, san: "c5", uci: "c7c5", pvSan: ["c5"], pvUci: ["c7c5"] }, ...fork.lines.slice(1)] };
  const text = "Black should play c5 here, gaining space on the queenside while the white king is busy on f4. Most players at this level find Nh3+ instead, which is also strong, but the quiet pawn move keeps every option. The lesson is that a calm pawn move can be the best choice when nothing is attacked and the king is safe.";
  expect(checkInsight(text, pawn).reasons).not.toContainEqual(expect.stringMatching(/best move/));
  expect(checkInsight(text.replaceAll("c5", "c6"), pawn).reasons).toContainEqual(expect.stringMatching(/best move c5/));
});

test("'second most popular' is not a claim about the top human move", () => {
  const text = "Nh3+ forks the king on f4 and the rook on g1, so after Ke5 Nxg1 Black has won the rook and is winning the ending. Ne6+ is the second most popular choice here, but the knight stays loose and White is winning after it. Before retreating an attacked piece, look for a check that hits something else.";
  expect(checkInsight(text, fork).ok).toBe(true);
  expect(checkInsight(text.replace("the second most popular", "the most popular"), fork).reasons).toContainEqual(expect.stringMatching(/most popular/));
});

describe("themes and ratings above 1900", () => {
  test("theme quotas fill rarest first, skip excluded puzzles and report shortfalls", () => {
    const { puzzles } = parsePuzzleCsv(csv);
    const tagged = puzzles.map((p, i) => ({ ...p, themes: i === 0 ? ["fork", "pin"] : i === 1 ? ["fork"] : ["pin"] }));
    const { chosen, counts, short } = sampleByTheme(tagged, { themes: ["fork", "pin", "zugzwang"], perTheme: 1, seed: "s", minPopularity: 0, minPlays: 0, exclude: new Set() });
    expect(chosen).toHaveLength(1);                       // one fork+pin puzzle covers both quotas
    expect(counts).toEqual({ fork: 1, pin: 1, zugzwang: 0 });
    expect(short).toEqual({ zugzwang: 0 });
    const without = sampleByTheme(tagged, { themes: ["fork"], perTheme: 5, seed: "s", minPopularity: 0, minPlays: 0, exclude: new Set([tagged[0]!.id]) });
    expect(without.chosen.map(p => p.puzzle.id)).toEqual([tagged[1]!.id]);
  });
  test("with no human model the prompt has no popularity section and the checker forbids popularity talk", () => {
    const strong: InsightFeatures = { ...fork, rating: 2300, human: null };
    const user = renderInsightPrompt(strong)[1]!.content;
    expect(user).toContain("Player rating: about 2300");
    expect(user).not.toMatch(/choose here|hard to find|most popular/);
    const text = "Nh3+ forks the king on f4 and the rook on g1, so after Ke5 Nxg1 Black has won the rook and is winning the ending. Ne6+ also gives check, but the knight stays loose and White is winning after it. Before retreating an attacked piece, look for a check that hits something else.";
    expect(checkInsight(text, strong).ok).toBe(true);
    expect(checkInsight(text + " Most players find Nh3+.", strong).reasons).toContainEqual(expect.stringMatching(/no human-move data/));
    expect(checkInsight(text + " Nh3+ is hard to find.", strong).ok).toBe(false);
  });
});

test("puzzle ids that differ only by case never share a feature file", async () => {
  const { mkdtemp, mkdir, rm } = await import("node:fs/promises");
  const { tmpdir } = await import("node:os");
  const { join } = await import("node:path");
  const { featureFile } = await import("../../finetune/insights/generate");
  const dir = await mkdtemp(join(tmpdir(), "luna-insights-"));
  try {
    await mkdir(join(dir, "features"));
    await Bun.write(join(dir, "features", "0UOzo.json"), JSON.stringify({ puzzleId: "0UOzo" }));
    expect(await featureFile(dir, "0UOzo")).toBe(join(dir, "features", "0UOzo.json"));
    const other = await featureFile(dir, "0UoZo");           // same name on macOS, distinct puzzle
    expect(other).not.toBe(join(dir, "features", "0UOzo.json"));
    const held = Bun.file(other);
    if (await held.exists()) expect((await held.json()).puzzleId).toBe("0UoZo");
  } finally { await rm(dir, { recursive: true, force: true }); }
});
