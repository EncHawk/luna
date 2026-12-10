import { afterEach, expect, spyOn, test } from "bun:test";
import { renderToStaticMarkup } from "react-dom/server";
import { readFileSync } from "node:fs";
import { parsePolicyLine } from "../../server/engine/maia-parser";
import { humanFlags } from "../../server/engine/maia";
import { evidencePacketSchema, humanLikeRequestSchema, humanLikeSchema } from "../../shared/schemas";
import { verificationContext } from "../../server/facts/narration";
import { selectClaims } from "../../server/narrator/claims";
import { verifyClaims } from "../../server/narrator/verify";
import { api } from "../../web/api/client";
import { HumanComparison, HumanVsEngine } from "../../web/components/HumanVsEngine";
import { useHumanStore } from "../../web/state/humanlike";
import { START_FEN } from "../../shared/constants";
import type { HumanLike } from "../../shared/types";
import flags from "../fixtures/maia/flags.json";
import packetJson from "../fixtures/evidence/01-start.json";

const data: HumanLike = { rating: 1500, moves: [{ uci: "e2e4", san: "e4", prob: 40 }], flags: ["hard_to_find", "popular_mistake"] };
const mocks: { mockRestore(): void }[] = [];
afterEach(() => { useHumanStore.getState().cancel(); for (const mock of mocks.splice(0)) mock.mockRestore(); });
test("parser reads every recorded P, not N/Q/WL, and ignores node summaries and malformed values", () => {
  const rows = readFileSync(new URL("../fixtures/maia/recorded.txt", import.meta.url), "utf8").trim().split("\n");
  const parsed = rows.map(parsePolicyLine);
  expect(parsed).toHaveLength(15); expect(parsed.every(Boolean)).toBe(true);
  expect(parsed.at(-1)).toEqual({ uci: "c4b5", prob: 45.75 });
  expect(parsed.reduce((sum, move) => sum + move!.prob, 0)).toBe(100);
  const sample = rows[0]!;
  for (const line of ["info string node (0) N: 1 (+ 0) (P: 100.0%)", "info depth 1 score cp 5", sample.replace("0.85%", "NaN%"), sample.replace("0.85%", "100.01%"), sample.replace("f3e3", "i3e3"), sample.replace("(P:", "(Q:")]) expect(parsePolicyLine(line)).toBeNull();
  expect(parsePolicyLine("info string a7a8q (7) N: 0 (+ 0) (P: 100.0%)")).toEqual({ uci: "a7a8q", prob: 100 });
});
test("flag fixtures enforce strict-under-10 and inclusive-at-10 boundaries", () => {
  for (const fixture of flags) expect(humanFlags("e2e4", [{ uci: "e2e4", san: "e4", prob: fixture.bestProb }], fixture.loss).map(String)).toEqual(fixture.flags);
  expect(humanFlags(undefined, data.moves, 0)).toEqual([]);
});
test("shared request and response schemas reject unsupported ratings, excess moves and >100 totals", () => {
  expect(humanLikeRequestSchema.safeParse({ fen: START_FEN, rating: 1200 }).success).toBe(false);
  expect(humanLikeSchema.safeParse({ ...data, moves: Array.from({ length: 6 }, () => data.moves[0]) }).success).toBe(false);
  expect(humanLikeSchema.safeParse({ ...data, moves: [{ ...data.moves[0], prob: 60 }, { ...data.moves[0], prob: 60 }] }).success).toBe(false);
});
test("human claims are checked against supplied policy, and altered probabilities are dropped", () => {
  const packet = evidencePacketSchema.parse({ ...packetJson, humanlike: data });
  const request = { fen: START_FEN, type: "human_vs_engine", level: "beginner", rating: 1500 } as const;
  const claims = selectClaims(packet, request), context = verificationContext(packet);
  const human = claims.find(c => c.type === "human_move")!;
  expect(verifyClaims([human], context)[0]!.status).toBe("verified");
  expect(human.type).toBe("human_move");
  if (human.type === "human_move") expect(verifyClaims([{ ...human, params: { ...human.params, prob: 99 } }], context)[0]!.status).toBe("dropped");
});
test("panel renders nothing without available lc0 and renders labelled bars/flags with Maia", () => {
  expect(renderToStaticMarkup(<HumanVsEngine maia={{ available: false, ratings: [] }} fen={START_FEN} lines={[]} disabled={false} />)).toBe("");
  expect(renderToStaticMarkup(<HumanVsEngine maia={undefined} fen={START_FEN} lines={[]} disabled={false} />)).toBe("");
  const enabled = renderToStaticMarkup(<HumanVsEngine maia={{ available: true, ratings: [1100, 1500] }} fen={START_FEN} lines={[]} disabled={false} />);
  expect(enabled).toContain("Human versus engine"); expect(enabled).toContain("1500");
  const markup = renderToStaticMarkup(<HumanComparison data={data} best={undefined} />);
  expect(markup).toContain('aria-label="e4 probability"'); expect(markup).toContain("40.00%");
  const authoritative = renderToStaticMarkup(<HumanComparison data={{ ...data, engineBest: evidencePacketSchema.parse(packetJson).lines[0]!.move, depth: 18 }} best={undefined} />);
  expect(authoritative).toContain("Engine first choice: a3 (depth 18)");
  expect(markup).toContain("Hard to find"); expect(markup).toContain("Popular mistake");
});
test("superseded position/rating requests abort and stale results never replace current data", async () => {
  let finish!: (value: HumanLike) => void, signal: AbortSignal | undefined;
  mocks.push(spyOn(api, "humanlike").mockImplementationOnce((_, __, current) => {
    signal = current; return new Promise(resolve => { finish = resolve; });
  }).mockResolvedValue({ ...data, rating: 1100 }));
  const first = useHumanStore.getState().load(START_FEN, 1500);
  await useHumanStore.getState().load(START_FEN, 1100); finish(data); await first;
  expect(signal?.aborted).toBe(true); expect(useHumanStore.getState().data?.rating).toBe(1100);
  expect(useHumanStore.getState().loading).toBe(false);
  useHumanStore.getState().cancel(); expect(useHumanStore.getState().data).toBeNull();
});
test("human comparison API failure exposes retry state without stale probabilities", async () => {
  mocks.push(spyOn(api, "humanlike").mockRejectedValue(new Error("lc0 offline")));
  await useHumanStore.getState().load(START_FEN, 1500);
  expect(useHumanStore.getState().error).toBe("lc0 offline"); expect(useHumanStore.getState().data).toBeNull();
  expect(useHumanStore.getState().loading).toBe(false);
});


test("default Maia rating is selected, missing weights announce fallback, and E pause is accessible", () => {
  const render = (ratings: number[]) => renderToStaticMarkup(<HumanVsEngine maia={{ available: true, ratings }} fen={START_FEN} lines={[]} disabled={false} paused />);
  expect(render([1100, 1500])).toContain('value="1500" selected=""');
  const fallback = render([1100]); expect(fallback).toContain("Saved rating 1500 is not installed; showing 1100");
  expect(fallback).toContain("Automatic comparison paused"); expect(fallback).toContain('role="status"');
});
