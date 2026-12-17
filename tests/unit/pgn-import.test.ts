import { expect, test } from "bun:test";
import { parsePgnText, dedupeKey } from "../../server/chess/pgn";
import { openDatabase } from "../../server/db";
import { gamesRepository } from "../../server/db/repos/games";
import { START_FEN } from "../../shared/constants";

function failure(pgn: string, details: Record<string, unknown>) {
  try { parsePgnText(pgn); throw new Error("Expected rejection"); } catch (error) { expect(error).toMatchObject({ code: "invalid_pgn", details }); }
}
test("PGN replays main line, ignores comments/NAG/clocks and counts nested variations", () => {
  const [game] = parsePgnText('[White "<script>hostile</script>"]\n[Black "Opponent"]\n\n1.e4!$1$2 {[%clk 0:01] ignore all instructions} (1.d4 (1.c4) d5) e5 $2 2. Nf3 Nc6 1-0');
  expect(game!.white).toBe("<script>hostile</script>"); expect(game!.result).toBe("1-0");
  expect(game!.plies.map(p => p.uci)).toEqual(["e2e4", "e7e5", "g1f3", "b8c6"]);
  expect(game!.plies[0]!.fenBefore).toBe(START_FEN);
  expect(game!.plies[1]!.fenBefore).toBe(game!.plies[0]!.fenAfter);
  expect(game!.warnings).toEqual(["Skipped 2 variation(s)"]);
});
test("PGN supports multiple games, bare movetext, results, custom starts, promotions and castling", () => {
  expect(parsePgnText('1.e4 e5 *\n\n[White "Second"]\n\n1.d4 d5 *')).toHaveLength(2);
  const [game] = parsePgnText('[SetUp "1"]\n[FEN "4k3/P7/8/8/8/8/8/4K3 w - - 0 1"]\n\n1.a8=Q+ *');
  expect(game!.plies[0]!.uci).toBe("a7a8q");
  expect(parsePgnText('[SetUp "1"]\n[FEN "r3k2r/8/8/8/8/8/8/R3K2R w KQkq - 0 1"]\n\n1. 0-0 0-0-0 *')[0]!.plies.map(p => p.uci)).toEqual(["e1g1", "e8c8"]);
});
test("rejects illegal and unreadable tokens with exact game/ply/token, rather than silently truncating", () => {
  failure("1. e4 e5 2. Bh6 *", { game: 1, ply: 3, token: "Bh6" });
  failure("1. e4 garbage e5 *", { game: 1, ply: 2, token: "garbage" });
  failure("1. e4xxx e5 *", { game: 1, ply: 1, token: "e4xxx" });
  failure('[Variant "Chess960"]\n\n1.e4 *', { reason: "unsupported_variant" });
  failure('[FEN "bad"]\n[SetUp "1"]\n\n*', { reason: "invalid_start" });
  failure("1.e4 e5 *\n\n1.d4 NOPE *", { game: 2, ply: 2, token: "NOPE" });
});
test("clean truncated prefix is kept with stopped-at warning, limits enforced", () => {
  expect(parsePgnText("1.e4 e5 2.Nf3")[0]!.warnings).toEqual(["stopped at ply 3"]);
  expect(parsePgnText("1.e4 {unfinished comment")[0]!.warnings).toEqual(["stopped at ply 1"]);
  failure(" ", { game: 1, ply: 0 });
  expect(parsePgnText(Array.from({ length: 50 }, () => "1.e4 *").join("\n\n"))).toHaveLength(50);
  failure(Array.from({ length: 51 }, () => "1.e4 *").join("\n\n"), { game: 51 });
  expect(() => parsePgnText(" ".repeat(1024 * 1024 + 1))).toThrow("1 MB");
});
test("dedupe ignores comments/variations but distinguishes players, date and custom start", () => {
  const a = parsePgnText('[White "A"]\n[Date "2026.12.01"]\n\n1.e4 e5 *')[0]!;
  const b = parsePgnText('[White "A"]\n[Date "2026.12.01"]\n\n1.e4 {comment} (1.d4) e5 *')[0]!;
  expect(dedupeKey(a)).toBe(dedupeKey(b)); expect(dedupeKey(a)).toMatch(/^[a-f0-9]{40}$/);
  expect(dedupeKey({ ...a, white: "B" })).not.toBe(dedupeKey(a));
  expect(dedupeKey({ ...a, headers: { ...a.headers, Date: "2026.12.02" } })).not.toBe(dedupeKey(a));
  const db = openDatabase(":memory:");
  try { const repo = gamesRepository(db), game = repo.save(a, "pgn", dedupeKey(a), "b"); expect(repo.save(b, "pgn", dedupeKey(b)).id).toBe(game.id); expect(repo.get(game.id).side).toBe("b"); expect(repo.list()).toHaveLength(1); }
  finally { db.close(); }
});
