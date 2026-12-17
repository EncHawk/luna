import { expect, test } from "bun:test";
import { hoverLine, hoverMotionPrefs, placeHoverBoard, playHoverLine } from "../../web/components/board/moveHover";
import { prefersReducedMotion } from "../../web/components/board/useBoardMotion";
import { START_FEN } from "../../shared/constants";

test("line steps from before-position through legal SAN with move numbers", () => {
  const { frames, valid } = hoverLine(START_FEN, ["e2e4", "e7e5", "g1f3"]);
  expect(valid).toBe(true);
  expect(frames.map(frame => frame.caption)).toEqual(["Before the move", "1.e4", "1.e4 e5", "1.e4 e5 2.Nf3"]);
  expect(frames[0]!.board[6]).toBe("PPPPPPPP");
  expect(frames[1]!.board[4]![4]).toBe("P");
  expect(frames[3]!.lastMove).toEqual({ uci: "g1f3", san: "Nf3" });
  expect(frames[3]!.turn).toBe("b");
});
test("black-to-move captions and checking SAN are calculated, not trusted", () => {
  const { frames, valid } = hoverLine("q3k3/8/8/8/8/8/8/4K3 b - - 0 17", ["a8a5"]);
  expect(valid).toBe(true);
  expect(frames[1]!.caption).toBe("17...Qa5+");
  expect(hoverLine("4k3/8/8/8/8/8/4Q3/4K3 w - - 0 1", ["e2b5"]).valid).toBe(false);
});
test("castling and promotion retain legal SAN and resulting pieces", () => {
  const castle = hoverLine("r3k2r/8/8/8/8/8/8/R3K2R w KQkq - 0 1", ["e1g1", "e8c8"]);
  expect(castle.valid).toBe(true);
  expect(castle.frames[2]!.caption).toBe("1.O-O O-O-O");
  expect(castle.frames[2]!.board[0]).toBe("..kr...r");
  const promotion = hoverLine("4k3/P7/8/8/8/8/8/4K3 w - - 0 1", ["a7a8q"]);
  expect(promotion.frames[1]!.lastMove!.san).toBe("a8=Q+");
  expect(promotion.frames[1]!.board[0]![0]).toBe("Q");
});
test("invalid continuation leaves only the original position", () => {
  for (const line of [["e2e5"], ["e2e4", "e2e3"], ["garbage"], ["e2e4x"]]) {
    const result = hoverLine(START_FEN, line);
    expect(result.valid).toBe(false);
    expect(result.frames).toHaveLength(1);
    expect(result.frames[0]!.board[6]).toBe("PPPPPPPP");
  }
  expect(hoverLine("bad fen", ["e2e4"]).frames[0]!.board).toEqual(Array(8).fill("........"));
  expect(hoverLine("8/8/8/8/8/8/8/4K3 w - - 0 1", ["e1e2"]).frames[0]!.board[7]).toBe("....K...");
});
test("placement follows pointer and flips horizontally and vertically", () => {
  const size = { width: 216, height: 280 }, viewport = { width: 800, height: 600 };
  expect(placeHoverBoard({ x: 100, y: 100 }, size, viewport)).toEqual({ left: 116, top: 116 });
  const flipped = placeHoverBoard({ x: 790, y: 590 }, size, viewport)!;
  expect(flipped.left).toBeLessThan(790 - size.width);
  expect(flipped.top).toBeLessThan(590 - size.height);
  expect(flipped.left + size.width).toBeLessThanOrEqual(792);
  expect(flipped.top + size.height).toBeLessThanOrEqual(592);
});
test("placement keeps clear of the whole hovered token and tiny viewports fail safe", () => {
  const token = { left: 20, top: 200, right: 780, bottom: 230 };
  const placed = placeHoverBoard({ x: 450, y: 215, rect: token }, { width: 216, height: 280 }, { width: 800, height: 600 })!;
  expect(placed.top).toBeGreaterThanOrEqual(token.bottom + 4);
  expect(placeHoverBoard(token, { width: 216, height: 280 }, { width: 100, height: 100 })).toBeNull();
});
test("reduced motion disables slides while retaining silent line stepping", () => {
  expect(hoverMotionPrefs(true)).toMatchObject({ animation: false, sounds: false });
  expect(hoverMotionPrefs(false)).toMatchObject({ animation: true, sounds: false });
});
test("playback starts before, advances every 800ms, holds and cancels", async () => {
  const originalSet = globalThis.setInterval, originalClear = globalThis.clearInterval;
  let tick: (() => void) | undefined, delay = 0, cleared = 0;
  globalThis.setInterval = ((fn: () => void, ms: number) => { tick = fn; delay = ms; return 42; }) as unknown as typeof setInterval;
  globalThis.clearInterval = (() => { cleared++; }) as typeof clearInterval;
  try {
    const seen: number[] = [], cancel = playHoverLine(3, ply => seen.push(ply));
    expect(seen).toEqual([0]); expect(delay).toBe(800);
    tick!(); tick!(); expect(seen).toEqual([0, 1, 2]); expect(cleared).toBe(1);
    cancel(); expect(cleared).toBe(2);
  } finally { globalThis.setInterval = originalSet; globalThis.clearInterval = originalClear; }
});

test("system reduced-motion preference is read safely and popup CSS suppresses slides", async () => {
  const original = Object.getOwnPropertyDescriptor(globalThis, "matchMedia");
  try {
    Object.defineProperty(globalThis, "matchMedia", { value: () => ({ matches: true }), configurable: true });
    expect(prefersReducedMotion()).toBe(true);
    expect(hoverMotionPrefs(prefersReducedMotion()).animation).toBe(false);
    Object.defineProperty(globalThis, "matchMedia", { value: undefined, configurable: true });
    expect(prefersReducedMotion()).toBe(false);
  } finally {
    if (original) Object.defineProperty(globalThis, "matchMedia", original);
    else delete (globalThis as { matchMedia?: unknown }).matchMedia;
  }
  const css = await Bun.file(new URL("../../web/components/board/MoveHoverBoard.css", import.meta.url)).text();
  expect(css).toContain("pointer-events: none");
  expect(css).toContain("@media (prefers-reduced-motion: reduce)");
  expect(css).toContain("animation: none");
});

test("DOMRect anchors with x/y still avoid the entire element on focus", () => {
  const rect = { x: 100, y: 100, left: 100, top: 100, right: 300, bottom: 130 };
  const placed = placeHoverBoard(rect, { width: 216, height: 280 }, { width: 800, height: 600 })!;
  expect(placed).toEqual({ left: 316, top: 146 });
});
