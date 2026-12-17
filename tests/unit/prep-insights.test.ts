import { expect, test } from "bun:test";
import fixtures from "../fixtures/prep-structures.json";
import { Position } from "../../server/chess/position";
import { middlegameInsights } from "../../server/prep/insights";
for (const fixture of fixtures) test(`deterministic ${fixture.name} formation`, () => {
  const insights = middlegameInsights(Position.fromStrictFen(fixture.fen));
  expect(insights.every(insight => insight.source === "board" && insight.fen === fixture.fen)).toBe(true);
  for (const id of fixture.expected) expect(insights.some(insight => insight.id === id)).toBe(true);
});
test("a neighbouring pawn disproves IQP; files and legal pawn contacts are board facts", () => {
  const original = fixtures[0]!.fen;
  const withNeighbour = original.replace("3P4", "2PP4");
  expect(middlegameInsights(Position.fromStrictFen(withNeighbour)).some(insight => insight.id === "iqp-w")).toBe(false);
  const p = Position.fromStrictFen("7k/8/8/3p4/8/8/2P5/K7 w - - 0 15");
  const insights = middlegameInsights(p); expect(insights.some(insight => insight.id === "pawn-contact-c2c4")).toBe(true);
  expect(insights.some(insight => insight.id === "file-w-e" && insight.text.includes("open"))).toBe(true);
});
