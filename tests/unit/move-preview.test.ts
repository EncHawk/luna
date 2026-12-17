import { expect, test } from "bun:test";
import { START_FEN } from "../../shared/constants";
import { createLongPress, createPreviewController, type ActivePreview, type Timers } from "../../web/components/board/preview/controller";
import { fenAfter, previewModel } from "../../web/components/board/preview/model";
import { GRACE_MS, INTENT_MS, LONG_PRESS_MS, type PreviewTarget } from "../../web/components/board/preview/types";
import { hoverMotionPrefs } from "../../web/components/board/moveHover";
import { exploredTarget } from "../../web/components/prep/previews";

/** Deterministic clock: nothing fires until `advance` is called. */
function clock() {
  let now = 0, next = 1; const jobs = new Map<number, { at: number; fn: () => void }>();
  const timers: Timers = { set: (fn, ms) => { const id = next++; jobs.set(id, { at: now + ms, fn }); return id; }, clear: id => { jobs.delete(id as number); } };
  const advance = (ms: number) => {
    const end = now + ms;
    for (;;) {
      const due = [...jobs.entries()].filter(([, job]) => job.at <= end).sort((a, b) => a[1].at - b[1].at)[0];
      if (!due) break;
      jobs.delete(due[0]); now = due[1].at; due[1].fn();
    }
    now = end;
  };
  return { timers, advance, pending: () => jobs.size };
}
const rect = { left: 10, top: 10, right: 60, bottom: 30 };
const target = (id: string): PreviewTarget => ({ fenBefore: START_FEN, line: ["e2e4", "e7e5"], label: id });
function setup() {
  const time = clock(), log: (ActivePreview | null)[] = [];
  const controller = createPreviewController({ onChange: active => log.push(active), timers: time.timers });
  return { time, controller, log, shown: () => controller.active()?.target.label };
}

test("hover intent: nothing opens before 120 ms, sweeping past a trigger never opens it", () => {
  const { time, controller, shown } = setup();
  controller.show("a", target("A"), rect);
  time.advance(INTENT_MS - 1); expect(shown()).toBeUndefined();
  time.advance(1); expect(shown()).toBe("A");
  controller.hide();
  controller.show("b", target("B"), rect); time.advance(50); controller.leave("b"); time.advance(1000);
  expect(shown()).toBeUndefined(); expect(time.pending()).toBe(0);
});
test("hide grace: stays 140 ms after leaving, and entering the popup keeps it", () => {
  const { time, controller, shown } = setup();
  controller.show("a", target("A"), rect, undefined, true); expect(shown()).toBe("A");
  controller.leave("a"); time.advance(GRACE_MS - 1); expect(shown()).toBe("A");
  controller.popupEnter(); time.advance(1000); expect(shown()).toBe("A");
  controller.popupLeave(); time.advance(GRACE_MS - 1); expect(shown()).toBe("A"); time.advance(1); expect(shown()).toBeUndefined();
  controller.show("a", target("A"), rect, undefined, true); controller.leave("a"); time.advance(100);
  controller.show("a", target("A"), rect); time.advance(1000); expect(shown()).toBe("A");
});
test("pinned: a deeper line shown for the same hovered trigger never replaces the opened one", () => {
  const { time, controller, shown } = setup();
  controller.show("row", target("depth 12"), rect); controller.show("row", target("depth 13"), rect); time.advance(INTENT_MS);
  expect(shown()).toBe("depth 12");
  controller.show("row", target("depth 20"), { ...rect, left: 12 }); controller.move("row", { ...rect, left: 14 });
  expect(shown()).toBe("depth 12"); expect(controller.active()!.anchor).toEqual({ ...rect, left: 14 });
  const serial = controller.active()!.serial;
  controller.show("row", target("depth 21"), rect); expect(controller.active()!.serial).toBe(serial);
  controller.leave("row"); time.advance(GRACE_MS);
  controller.show("row", target("depth 22"), rect); time.advance(INTENT_MS); expect(shown()).toBe("depth 22");
});
test("switching triggers swaps only after intent; abandoning the new one lets the old one close", () => {
  const { time, controller, shown } = setup();
  controller.show("a", target("A"), rect, undefined, true);
  controller.leave("a"); controller.show("b", target("B"), rect); time.advance(INTENT_MS - 1); expect(shown()).toBe("A");
  time.advance(1); expect(shown()).toBe("B");
  controller.leave("b"); controller.show("c", target("C"), rect); time.advance(60); controller.leave("c");
  time.advance(GRACE_MS); expect(shown()).toBeUndefined(); expect(time.pending()).toBe(0);
});
test("Escape-style hide is immediate and pointer moves cannot reopen it", () => {
  const { time, controller, shown } = setup();
  controller.show("a", target("A"), rect, undefined, true); controller.hide(); expect(shown()).toBeUndefined();
  controller.move("a", rect); time.advance(1000); expect(shown()).toBeUndefined();
  controller.show("scope|x", target("X"), rect, undefined, true); controller.hide("other|"); expect(shown()).toBe("X");
  controller.hide("scope|"); expect(shown()).toBeUndefined();
});
test("one popup at a time: a second trigger can never stack a second active preview", () => {
  const { controller, log } = setup();
  controller.show("a", target("A"), rect, undefined, true); controller.show("b", target("B"), rect, undefined, true);
  expect(controller.active()!.target.label).toBe("B");
  expect(log.filter(Boolean).length).toBe(2); expect(log.at(-1)!.owner).toBe("b");
});

test("invalid or illegal lines never show a continuation", () => {
  for (const line of [["e2e5"], ["e2e4", "e2e3"], ["garbage"], ["e2e4", "e7e5", "g1f3", "b8c6", "f1b5", "a7a6", "b5a4", "g8f6", "e1g1", "f8e7", "f1e1", "b7b5", "a4b3", "d7d6", "a2a1"]]) {
    const model = previewModel({ fenBefore: START_FEN, line });
    expect(model.valid).toBe(false); expect(model.frames).toHaveLength(1); expect(model.frames[0]!.board[6]).toBe("PPPPPPPP");
  }
  // The whole line is validated even when the illegal move would sit beyond the animated cap.
  const late = previewModel({ fenBefore: START_FEN, line: ["e2e4", "e7e5", "g1f3", "b8c6", "f1b5", "a7a6", "b5a4", "g8f6", "e1g1", "f8e7", "f1e1", "b7b5", "a4b3", "d7d6", "e1e8"], maxPlies: 3 });
  expect(late.valid).toBe(false); expect(late.frames).toHaveLength(1);
  expect(previewModel({ fenBefore: "not a fen", line: ["e2e4"] }).valid).toBe(false);
});
test("default cap is 10 plies, configurable, with a visible truncation marker", () => {
  const line = ["e2e4", "e7e5", "g1f3", "b8c6", "f1b5", "a7a6", "b5a4", "g8f6", "e1g1", "f8e7", "f1e1", "b7b5"];
  const capped = previewModel({ fenBefore: START_FEN, line });
  expect(capped.frames).toHaveLength(11); expect(capped.truncated).toBe(true); expect(capped.frames.at(-1)!.caption.endsWith(" …")).toBe(true);
  expect(capped.frames[1]!.caption).toBe("1.e4");
  const short = previewModel({ fenBefore: START_FEN, line, maxPlies: 3 }); expect(short.frames).toHaveLength(4);
  const all = previewModel({ fenBefore: START_FEN, line, maxPlies: 99 }); expect(all.frames).toHaveLength(13); expect(all.truncated).toBe(false);
});
test("fenAfter replays UCI and refuses illegal paths", () => {
  expect(fenAfter(START_FEN, ["e2e4", "e7e5"])).toBe("rnbqkbnr/pppp1ppp/8/4p3/4P3/8/PPPP1PPP/RNBQKBNR w KQkq - 0 2");
  expect(fenAfter(START_FEN, [])).toBe(START_FEN);
  expect(fenAfter(START_FEN, ["e2e5"])).toBeNull(); expect(fenAfter("bad", [])).toBeNull();
});
test("reduced motion turns board animation off", () => {
  expect(hoverMotionPrefs(true).animation).toBe(false); expect(hoverMotionPrefs(false).animation).toBe(true);
});
test("reduced motion shows the final frame with step buttons instead of autoplay", async () => {
  const source = await Bun.file(new URL("../../web/components/board/MoveHoverBoard.tsx", import.meta.url)).text();
  expect(source).toContain("reduced ? (setStep({ key, ply: last })"); expect(source).toContain('aria-label="Previous move"'); expect(source).toContain('aria-label="Next move"');
});

test("touch long-press fires once after the delay; movement or release cancels it", () => {
  const time = clock(), press = createLongPress(time.timers); let fired = 0;
  press.start(100, 100, () => fired++); time.advance(LONG_PRESS_MS - 1); expect(fired).toBe(0);
  time.advance(1); expect(fired).toBe(1); expect(press.consumeFired()).toBe(true); expect(press.consumeFired()).toBe(false);
  press.start(100, 100, () => fired++); press.moved(104, 103); time.advance(LONG_PRESS_MS); expect(fired).toBe(2);
  press.start(100, 100, () => fired++); press.moved(140, 100); time.advance(LONG_PRESS_MS * 2); expect(fired).toBe(2); expect(press.consumeFired()).toBe(false);
  press.start(0, 0, () => fired++); press.cancel(); time.advance(LONG_PRESS_MS * 2); expect(fired).toBe(2);
});

test("explored-position preview walks from the board position, then continues with the best line", () => {
  const analysis = { fen: "x", depth: 18, multipv: 1, engine: "f", terminal: null, winner: null, score: { cp: 30, mate: null, winPct: 55 }, evidence: null,
    lines: [{ rank: 1, move: { uci: "g1f3" }, score: { cp: 30, mate: null, winPct: 55 }, depth: 18, pvUci: ["g1f3", "b8c6"], pvSan: ["Nf3", "Nc6"] }] } as never;
  const result = { path: ["e2e4", "e7e5"], analysis, insights: [], narration: [] };
  const fromHere = exploredTarget(result, START_FEN, { fen: "after-e4", path: ["e2e4"] });
  expect(fromHere.fenBefore).toBe("after-e4"); expect(fromHere.line).toEqual(["e7e5", "g1f3", "b8c6"]); expect(fromHere.maxPlies).toBe(1 + 6);
  const elsewhere = exploredTarget(result, START_FEN, { fen: "other", path: ["d2d4"] });
  expect(elsewhere.fenBefore).toBe(START_FEN); expect(elsewhere.line).toEqual(["e2e4", "e7e5", "g1f3", "b8c6"]);
  expect(elsewhere.evalLabel).toContain("d18");
  expect(previewModel(elsewhere).valid).toBe(true);
});
