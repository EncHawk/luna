import { afterEach, expect, spyOn, test } from "bun:test";
import { renderToStaticMarkup } from "react-dom/server";
import { readSse, streams, analysisStream } from "../../web/api/stream";
import { useStore } from "../../web/state/store";
import { api } from "../../web/api/client";
import { EvalBar, evalLabel } from "../../web/components/EvalBar";
import { PvLines } from "../../web/components/PvLines";
import { arrowCoordinates } from "../../web/components/board/Arrows";
import { Position } from "../../server/chess/position";
import { START_FEN } from "../../shared/constants";
import type { AnalysisResult, Line, PositionView } from "../../shared/types";

const position = Position.fromFen(START_FEN);
const line: Line = { rank: 1, move: position.legalMoves().find(m => m.uci === "e2e4")!, score: { cp: 30, mate: null, winPct: 65 }, depth: 18, pvUci: ["e2e4", "e7e5", "g1f3"], pvSan: ["e4", "e5", "Nf3"] };
const result: AnalysisResult = { fen: START_FEN, engine: "Fake", depth: 18, multipv: 1, terminal: null, winner: null, score: line.score, lines: [line], evidence: null };
const mocks: { mockRestore(): void }[] = [];
afterEach(() => {
  useStore.getState().stopAnalysis(); useStore.getState().exitPreview();
  for (const mock of mocks.splice(0)) mock.mockRestore();
});
function backend() {
  mocks.push(spyOn(api, "position").mockImplementation(async ({ fen, moves }) => {
    let p = Position.fromFen(fen);
    for (const move of moves ?? []) p = p.play(move);
    return p.view();
  }));
}
test("SSE parser handles fragmented UTF-8, CRLF, comments and multiline data", async () => {
  const bytes = new TextEncoder().encode(': heartbeat\r\nevent: progress\r\ndata: {"text":"♞",\r\ndata: "depth":6}\r\n\r\nevent: done\ndata: {}\n\n');
  const response = new Response(new ReadableStream({ start(controller) { for (const byte of bytes) controller.enqueue(new Uint8Array([byte])); controller.close(); } }));
  const events = [];
  for await (const event of readSse(response)) events.push(event);
  expect(events).toEqual([{ event: "progress", data: '{"text":"♞",\n"depth":6}' }, { event: "done", data: "{}" }]);
});
test("analysis client validates events, reports server errors and rejects truncated streams", async () => {
  const mock = spyOn(globalThis, "fetch"); mocks.push(mock);
  mock.mockResolvedValueOnce(new Response(`event: done\ndata: ${JSON.stringify(result)}\n\n`));
  const updates = []; for await (const update of analysisStream(START_FEN, new AbortController().signal)) updates.push(update);
  expect(updates).toEqual([result]);
  for (const body of ['event: error\ndata: {"error":{"code":"engine_timeout","message":"Timed out"}}\n\n', ': heartbeat\n\n']) {
    mock.mockResolvedValueOnce(new Response(body));
    const collect = async () => { for await (const _ of analysisStream(START_FEN, new AbortController().signal)) {} };
    await expect(collect()).rejects.toThrow();
  }
});
test("position changes cancel a pending debounce and an active stream; stale data cannot win", async () => {
  backend(); await useStore.getState().reset();
  let signal: AbortSignal | undefined, finish!: () => void;
  const mock = spyOn(streams, "analysis").mockImplementation(async function* (_, current) {
    signal = current;
    await new Promise<void>(resolve => { finish = resolve; });
    yield result;
  }); mocks.push(mock);
  useStore.getState().startAnalysis(); await useStore.getState().playMove("e2e4"); await Bun.sleep(270);
  expect(mock).not.toHaveBeenCalled();
  useStore.getState().startAnalysis(); await Bun.sleep(270);
  expect(signal?.aborted).toBe(false);
  await useStore.getState().playMove("e7e5"); expect(signal?.aborted).toBe(true);
  finish(); await Bun.sleep(5);
  expect(useStore.getState().analysis.status).toBe("idle");
  expect(useStore.getState().analysis.lines).toEqual([]);
});
test("preview uses server positions, preserves history and handles rapid steps and exit", async () => {
  backend(); const state = useStore.getState(); await state.reset();
  const before = useStore.getState().view;
  await state.enterPreview(line); expect(useStore.getState().preview?.view?.fen).toBe(position.play("e2e4").fen());
  await state.stepPreview(1); expect(useStore.getState().preview?.view?.fen).toBe(position.play("e2e4").play("e7e5").fen());
  expect(useStore.getState().view).toBe(before); expect(useStore.getState().history).toEqual([]);
  let oldSignal: AbortSignal | undefined, finish!: (view: PositionView) => void;
  mocks.push(spyOn(api, "position").mockImplementationOnce((_, signal) => {
    oldSignal = signal; return new Promise(resolve => { finish = resolve; });
  }).mockResolvedValue(position.view()));
  const stale = state.stepPreview(1); await state.enterPreview(line, 0);
  finish(position.play("e2e4").view()); await stale;
  expect(oldSignal?.aborted).toBe(true); expect(useStore.getState().preview?.ply).toBe(0);
  state.exitPreview(); expect(useStore.getState().preview).toBeNull(); expect(useStore.getState().view).toBe(before);
});
test("eval and PV markup expose White scores, flip orientation and usable preview/play controls", () => {
  expect(evalLabel(line.score)).toBe("+0.30");
  expect(evalLabel({ cp: null, mate: -3, winPct: 0 })).toBe("−M3");
  const bar = renderToStaticMarkup(<EvalBar score={line.score} orientation="b" loading={false} />);
  expect(bar).toContain('aria-valuenow="65"'); expect(bar).toContain("flipped"); expect(bar).toContain("height:65%");
  const rows = renderToStaticMarkup(<PvLines lines={[line]} loading={false} disabled={false} onHover={() => {}} onPreview={() => {}} onPlay={() => {}} />);
  expect(rows).toContain("Play e4 (line 1, +0.30: e4 e5 Nf3"); expect(rows).toContain("<strong>e4</strong>");
  expect(rows).not.toContain("pv-play"); expect(rows.match(/<button/g)).toHaveLength(1);
  const viewOnly = renderToStaticMarkup(<PvLines lines={[line]} loading={false} disabled={false} onHover={() => {}} onPreview={() => {}} />);
  expect(viewOnly).toContain("Line 1, +0.30: e4 e5 Nf3"); expect(viewOnly).not.toContain("Play e4");
  expect(arrowCoordinates({ from: "e2", to: "e4" }, "w")).toEqual({ x1: 450, y1: 650, x2: 450, y2: 450 });
  expect(arrowCoordinates({ from: "e2", to: "e4" }, "b")).toEqual({ x1: 350, y1: 150, x2: 350, y2: 350 });
});
