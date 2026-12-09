import { expect, test } from "bun:test";
import fixtures from "../fixtures/uci-logs/info.json";
import { parseInfoLine, parseIdLine, parseBestMoveLine, stockfishVersion } from "../../server/engine/uci-parser";

for (const fixture of fixtures) {
  test(`info: ${fixture.line || "empty"}`, () => expect<unknown>(parseInfoLine(fixture.line)).toEqual(fixture.expected));
}
test("id and version records", () => {
  expect(parseIdLine("id name Stockfish 17.1")).toEqual({ field: "name", value: "Stockfish 17.1" });
  expect(parseIdLine("id author the Stockfish developers")).toEqual({ field: "author", value: "the Stockfish developers" });
  expect(parseIdLine("id name")).toBeNull();
  expect(stockfishVersion("Stockfish 17.1")).toBe("17.1");
  expect(stockfishVersion("Some other engine 99")).toBeNull();
});
test("bestmove, ponder, terminal and malformed output", () => {
  expect(parseBestMoveLine("bestmove e2e4 ponder e7e5")).toEqual({ bestmove: "e2e4", ponder: "e7e5" });
  expect(parseBestMoveLine("bestmove e7e8q")).toEqual({ bestmove: "e7e8q" });
  for (const move of ["0000", "(none)"]) expect(parseBestMoveLine(`bestmove ${move}`)).toEqual({ bestmove: null });
  for (const line of ["bestmove", "bestmove e2e9", "bestmove e2e4 ponder bad", "bestmove e2e4 trailing", "info depth 1"]) expect(parseBestMoveLine(line)).toBeNull();
});
