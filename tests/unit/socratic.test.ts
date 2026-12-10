import { expect, test } from "bun:test";
import { START_FEN } from "../../shared/constants";
import { evidencePacketSchema, socraticStartSchema, socraticRoundSchema, socraticHintSchema } from "../../shared/schemas";
import { nextHint, socraticScore } from "../../server/training/hints";
import { SocraticRounds } from "../../server/training/socratic";
import type { Analyzer } from "../../server/engine/analyze";
import cases from "../fixtures/evidence-cases.json";
for (const c of cases) test(`hint ladder withholds destination and moves: ${c.id}`, async () => {
  const packet = evidencePacketSchema.parse(await Bun.file(new URL(`../fixtures/evidence/${c.id}.json`, import.meta.url)).json());
  if (!packet.lines.length) { expect(() => nextHint(packet, 1)).toThrow(); return; }
  const best = packet.lines[0]!.move;
  for (let level = 1; level <= 3; level++) {
    const hint = socraticHintSchema.parse(nextHint(packet, level)), json = JSON.stringify(hint);
    expect(json.toLowerCase()).not.toContain(best.to); expect(json).not.toContain(best.uci);
    expect(json).not.toContain('"bestMove"'); expect(json).not.toContain('"pvSan"'); expect(json).not.toContain('"arrows"');
    expect(hint.level).toBe(level); expect(hint.scoreCap).toBe([90, 70, 50][level - 1]!);
    expect(hint.text.match(/\b[a-h][1-8]\b/g) ?? []).toEqual(level === 2 ? [best.from] : []);
    expect(hint.highlight).toEqual(level === 2 ? [best.from] : []);
    if (level === 3) expect(hint.text).toContain(`${best.to[0]}-file`);
    expect(hint.claims[0]!.status).toBe(hint.claims[0]!.type === "principle" ? "principle" : "verified");
  }
  expect(() => nextHint(packet, 4)).toThrow();
});
test("hint data is independently checked and never echoes packet text", async () => {
  const packet = evidencePacketSchema.parse(await Bun.file(new URL("../fixtures/evidence/02-absolute-pin.json", import.meta.url)).json());
  for (const f of [...packet.facts.w, ...packet.facts.b]) f.text = `Play ${packet.lines[0]!.move.uci} now!`;
  expect(JSON.stringify(nextHint(packet, 1))).not.toContain("Play");
  packet.lines[0]!.move.uci = "e2e5";
  expect(() => nextHint(packet, 2)).toThrow("verified");
});
for (const [loss, expected] of [[0, [100, 90, 70, 50]], [2, [91, 90, 70, 50]], [5, [80, 80, 70, 50]], [10, [64, 64, 64, 50]], [15, [51, 51, 51, 50]], [30, [25, 25, 25, 25]], [100, [0, 0, 0, 0]]] as const) test(`rounded accuracy and hint caps at loss ${loss}`, () => {
  expect([0, 1, 2, 3].map(n => socraticScore(loss, n))).toEqual([...expected]);
});
test("invalid cap inputs are rejected", () => {
  for (const n of [-1, 4, .5, NaN]) expect(() => socraticScore(0, n)).toThrow();
  for (const loss of [-1, 101, NaN, Infinity]) expect(() => socraticScore(loss, 0)).toThrow();
});
test("source schema rejects score/answer overrides and mismatched source fields", () => {
  expect(socraticStartSchema.parse({ source: "board", fen: START_FEN })).toBeDefined();
  for (const v of [{ source: "board" }, { source: "board", fen: START_FEN, hintsUsed: 0 }, { source: "review", reviewId: "r", fen: START_FEN }, { source: "card", cardId: "c", scoreCap: 100 }]) expect(socraticStartSchema.safeParse(v).success).toBe(false);
});
test("start withholds the answer, needs no engine, rejects terminal positions and bounds handle lifetime", () => {
  let now = 0;
  const rounds = new SocraticRounds({} as Analyzer, { now: () => now, ttlMs: 10, limit: 1 });
  const first = socraticRoundSchema.parse(rounds.startSocratic(START_FEN));
  expect(Object.keys(first).sort()).toEqual(["handleId", "hintsUsed", "position", "scoreCap"]);
  expect(() => rounds.reveal(first.handleId, "beginner")).toThrow("Confirm");
  expect(() => rounds.startSocratic(START_FEN)).toThrow("Too many");
  now = 11; expect(() => rounds.reveal(first.handleId, "beginner")).toThrow("expired");
  expect(() => rounds.startSocratic("7k/6Q1/6K1/8/8/8/8/8 b - - 0 1")).toThrow("legal move");
  expect(() => rounds.startSocratic("7k/5Q2/6K1/8/8/8/8/8 b - - 0 1")).toThrow("legal move");
  expect(rounds.startSocratic(START_FEN).handleId).not.toBe(first.handleId);
});

test("hint origin/destination come from legal replay rather than packet move metadata", async () => {
  const packet = evidencePacketSchema.parse(await Bun.file(new URL("../fixtures/evidence/01-start.json", import.meta.url)).json());
  const actual = packet.lines[0]!.move.from;
  packet.lines[0]!.move.from = "h8"; packet.lines[0]!.move.to = "h1";
  expect(nextHint(packet, 2).highlight).toEqual([actual]);
});

test("hint style follows the explanation preference without changing caps or leaking answers", async () => {
  const packet = evidencePacketSchema.parse(await Bun.file(new URL("../fixtures/evidence/01-start.json", import.meta.url)).json());
  for (const step of [1, 2, 3]) {
    const hints = (["beginner", "intermediate", "advanced"] as const).map(level => nextHint(packet, step, level));
    expect(new Set(hints.map(h => h.text)).size).toBeGreaterThan(1);
    for (const hint of hints) {
      expect(hint.scoreCap).toBe([90, 70, 50][step - 1]!);
      expect(JSON.stringify(hint)).not.toContain(packet.lines[0]!.move.to);
      expect(hint.claims).toEqual(hints[0]!.claims);
    }
  }
});
