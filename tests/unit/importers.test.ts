import { expect, test } from "bun:test";
import { fetchLichessGames, fetchLichessGame, lichessGameId, detectSide } from "../../server/importers/lichess";
import { fetchChesscomMonth } from "../../server/importers/chesscom";
import { upstreamText, USER_AGENT, type Fetcher } from "../../server/importers/http";
const lichess = await Bun.file(new URL("../fixtures/imports/lichess.pgn", import.meta.url)).text();
const chesscom = await Bun.file(new URL("../fixtures/imports/chesscom.json", import.meta.url)).text();
test("recorded Lichess response: endpoint parameters, PGN Accept, app User-Agent, side detection", async () => {
  let called = false;
  const fetcher: Fetcher = async (url, init) => { called = true; const parsed = new URL(url); expect(parsed.origin + parsed.pathname).toBe("https://lichess.org/api/games/user/DrNykterstein"); expect(Object.fromEntries(parsed.searchParams)).toEqual({ max: "2", since: "1700000000000", color: "black" }); expect(new Headers(init.headers).get("Accept")).toBe("application/x-chess-pgn"); expect(new Headers(init.headers).get("User-Agent")).toBe(USER_AGENT); return new Response(lichess); };
  const result = await fetchLichessGames("DrNykterstein", { max: 2, since: 1700000000000, side: "b", fetcher });
  expect(called).toBe(true); expect(result.games).toHaveLength(2); expect(result.games[0]!.plies).toHaveLength(80);
  for (const game of result.games) expect(detectSide(game, "drnykterstein")).toBe(game.white.toLowerCase() === "drnykterstein" ? "w" : "b");
  expect(detectSide(result.games[0]!, "SomeoneElse")).toBeUndefined();
});
test("Lichess single game validates fixed-host ids/URLs", async () => {
  const game = (await fetchLichessGames("DrNykterstein", { fetcher: async () => new Response(lichess) })).games[0]!;
  const result = await fetchLichessGame("https://lichess.org/abcdefgh/black", { fetcher: async (url, init) => { expect(url).toBe("https://lichess.org/game/export/abcdefgh"); expect(new Headers(init.headers).get("User-Agent")).toBe(USER_AGENT); return new Response(game.pgn); } });
  expect(result.plies).toHaveLength(80); expect(lichessGameId("abcdefgh")).toBe("abcdefgh");
  for (const bad of ["http://localhost/abcdefgh", "https://evil.test/abcdefgh", "https://lichess.org@evil.test/abcdefgh", "abcdefghi", "../../etc"]) expect(() => lichessGameId(bad)).toThrow();
});
test("Lichess serializes requests even across user/single-game calls and after failures", async () => {
  let active = 0, peak = 0;
  const fetcher: Fetcher = async () => { active++; peak = Math.max(peak, active); await new Promise(r => setTimeout(r, 10)); active--; return new Response(lichess); };
  await Promise.all([fetchLichessGames("A", { fetcher }), fetchLichessGames("B", { fetcher })]); expect(peak).toBe(1);
  await expect(fetchLichessGames("A", { fetcher: async () => { throw new Error("network"); } })).rejects.toMatchObject({ code: "upstream_error" });
  expect((await fetchLichessGames("A", { fetcher })).games).toHaveLength(2);
});
test("recorded chess.com response: padded archive month, app header and case-insensitive side", async () => {
  const games = await fetchChesscomMonth("HiKaRu", 2026, 1, { fetcher: async (url, init) => { expect(url).toBe("https://api.chess.com/pub/player/HiKaRu/games/2026/01"); expect(new Headers(init.headers).get("User-Agent")).toBe(USER_AGENT); expect(new Headers(init.headers).get("Accept")).toBe("application/json"); return new Response(chesscom); } });
  expect(games).toHaveLength(2); expect(games.every(g => g.side === "w" || g.side === "b")).toBe(true); expect(games[0]!.game.plies.length).toBeGreaterThan(0);
});
test("upstream rate limits, network errors, malformed JSON, size and cancellation are named failures", async () => {
  await expect(fetchLichessGames("A", { fetcher: async () => new Response("", { status: 429 }) })).rejects.toMatchObject({ code: "upstream_error", details: { retryAfter: 60, status: 429 } });
  await expect(fetchChesscomMonth("hikaru", 2026, 1, { fetcher: async () => new Response("not json") })).rejects.toMatchObject({ code: "upstream_error" });
  await expect(upstreamText("https://lichess.org", "text/plain", async () => { throw new Error("network"); })).rejects.toMatchObject({ code: "upstream_error" });
  await expect(upstreamText("https://lichess.org", "text/plain", async () => new Response("x".repeat(1024 * 1024 + 1)))).rejects.toMatchObject({ code: "upstream_error" });
  const signal = AbortSignal.abort(); await expect(upstreamText("https://lichess.org", "text/plain", async () => { throw new Error("abort"); }, signal)).rejects.toMatchObject({ code: "aborted" });
  const many = JSON.parse(chesscom); many.games = Array(51).fill(many.games[0]);
  await expect(fetchChesscomMonth("hikaru", 2026, 1, { fetcher: async () => new Response(JSON.stringify(many)) })).rejects.toMatchObject({ code: "upstream_error" });
  expect((await fetchLichessGames("A", { fetcher: async () => new Response("") })).games).toEqual([]);
});
