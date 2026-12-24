import { afterEach, expect, test } from "bun:test";
import { renderToStaticMarkup } from "react-dom/server";
import { settingsSchema, settingsUpdateSchema } from "../../shared/schemas";
import { START_FEN } from "../../shared/constants";
import type { Move, Settings, Square } from "../../shared/types";
import { Position } from "../../server/chess/position";
import { brushFor, toggleShape, type DrawnShape } from "../../web/components/board/shapes";
import { diffBoards, moveSound, soundFor } from "../../web/components/board/animation";
import { SettingsPanel } from "../../web/components/SettingsPanel";
import { SOUND_SETS } from "../../web/components/board/prefs";
import { playBoardSound, RECIPES, setAudioFactory } from "../../web/components/board/sounds";
import { promotionLayout, PromotionDialog } from "../../web/components/board/PromotionDialog";
import { clientToBoard } from "../../web/components/board/useBoardInput";
import { Board } from "../../web/components/board/Board";
import { BoardSettingsFields } from "../../web/components/board/BoardSettings";
import { shortcutFor } from "../../web/hooks/shortcuts";
import { useSettingsStore } from "../../web/state/settings";

const original = useSettingsStore.getState().settings;
afterEach(() => { setAudioFactory(null); prefs = {}; });
// Server rendering reads the store's initial snapshot, so preferences are passed through the Board's override prop.
let prefs: Partial<Settings["board"]> = {};
const withBoard = (board: Partial<Settings["board"]>) => { prefs = { ...prefs, ...board }; };
const boardOf = (fen: string) => Position.fromFen(fen).view();
const render = (fen = START_FEN, props: Partial<Parameters<typeof Board>[0]> = {}) => {
  const view = boardOf(fen);
  return renderToStaticMarkup(<Board board={view.board} legalMoves={view.legalMoves} turn={view.turn} orientation="w" interactive onMove={() => {}} prefs={prefs} {...props} />);
};

test("board preferences are one additive settings key with defaults for old databases", () => {
  const old = settingsSchema.parse({ theme: "dark" });
  expect(old.board).toEqual({ theme: "violet", pieceSize: "large", coordinates: "inside", animation: true, sounds: true, soundSet: "wood", bestMoveArrow: true });
  expect(settingsSchema.parse({ board: { theme: "wood", sounds: false } }).board).toMatchObject({ theme: "wood", sounds: false, soundSet: "wood" });
  expect(settingsUpdateSchema.parse({ board: { ...old.board, sounds: true } }).board?.sounds).toBe(true);
  expect(() => settingsSchema.parse({ board: { theme: "neon" } })).toThrow();
  expect(() => settingsSchema.parse({ board: { colour: "green" } })).toThrow();
});

test("modifier keys pick the drawing brush", () => {
  expect(brushFor({})).toBe("green");
  expect(brushFor({ shiftKey: true })).toBe("red");
  expect(brushFor({ altKey: true })).toBe("blue");
  expect(brushFor({ ctrlKey: true })).toBe("blue");
  expect(brushFor({ metaKey: true })).toBe("blue");
  expect(brushFor({ shiftKey: true, altKey: true })).toBe("yellow");
});

test("drawing a shape toggles it, recolours it, and never mutates the list", () => {
  const arrow: DrawnShape = { from: "e2", to: "e4", brush: "green" }, circle: DrawnShape = { from: "d5", to: "d5", brush: "red" };
  const first = toggleShape([], arrow);
  expect(first).toEqual([arrow]);
  const both = toggleShape(first, circle);
  expect(both).toEqual([arrow, circle]);
  expect(toggleShape(both, { ...arrow, brush: "blue" })).toEqual([{ ...arrow, brush: "blue" }, circle]);
  expect(toggleShape(both, arrow)).toEqual([circle]);
  expect(both).toEqual([arrow, circle]);
});

test("board diff finds slides for moves, captures, castling and promotion", () => {
  const start = boardOf(START_FEN).board;
  const e4 = Position.fromFen(START_FEN).play("e2e4");
  expect(diffBoards(start, e4.view().board)).toEqual([{ from: "e2", to: "e4", letter: "P" }]);
  const castle = Position.fromFen("r3k2r/8/8/8/8/8/8/R3K2R w KQkq - 0 1");
  expect(diffBoards(castle.view().board, castle.play("e1g1").view().board).map(m => `${m.letter}${m.from}${m.to}`).sort()).toEqual(["Ke1g1", "Rh1f1"]);
  const capture = Position.fromFen("4k3/8/8/3p4/4P3/8/8/4K3 w - - 0 1");
  expect(diffBoards(capture.view().board, capture.play("e4d5").view().board)).toEqual([{ from: "e4", to: "d5", letter: "P" }]);
  const promote = Position.fromFen("4k3/P7/8/8/8/8/8/4K3 w - - 0 1");
  expect(diffBoards(promote.view().board, promote.play("a7a8q").view().board)).toEqual([]);
  expect(diffBoards(null, start)).toEqual([]);
  expect(diffBoards(start, start)).toEqual([]);
  // Jumping several plies at once still slides each piece to its nearest matching origin.
  const jump = Position.fromFen(START_FEN).play("e2e4").play("e7e5").play("g1f3");
  expect(diffBoards(start, jump.view().board).map(m => `${m.from}${m.to}`).sort()).toEqual(["e2e4", "e7e5", "g1f3"]);
});

test("sound choice: capture when material leaves the board, move otherwise", () => {
  const capture = Position.fromFen("4k3/8/8/3p4/4P3/8/8/4K3 w - - 0 1");
  expect(soundFor(capture.view().board, capture.play("e4d5").view().board)).toBe("capture");
  const start = boardOf(START_FEN).board;
  expect(soundFor(start, Position.fromFen(START_FEN).play("g1f3").view().board)).toBe("move");
  expect(soundFor(start, start)).toBeNull();
  expect(soundFor(null, start)).toBeNull();
});

test("check, mate, castling and promotion sound once, when played and not when stepped back over", () => {
  const sound = (fen: string, uci: string, san: string) => {
    const before = Position.fromFen(fen).view().board, after = Position.fromFen(fen).play(uci).view().board;
    expect(moveSound(after, before, { uci, san })).not.toBe("mate"); expect(moveSound(after, before, { uci, san })).not.toBe("check");
    return moveSound(before, after, { uci, san });
  };
  expect(sound("4k3/8/8/8/8/8/8/4K2R w K - 0 1", "h1h8", "Rh8+")).toBe("check");
  expect(sound("6k1/5ppp/8/8/8/8/8/4K2R w K - 0 1", "e1g1", "O-O")).toBe("castle");
  expect(sound("8/P7/8/8/8/8/k7/4K3 w - - 0 1", "a7a8q", "a8=Q")).toBe("promote");
  expect(sound("6k1/5ppp/8/8/8/8/8/R3K3 w - - 0 1", "a1a8", "Ra8#")).toBe("mate");
  expect(sound(START_FEN, "g1f3", "Nf3")).toBe("move");
});

test("every sound set covers every event at a safe level", () => {
  for (const set of SOUND_SETS) for (const tones of Object.values(RECIPES[set.value])) {
    expect(tones.length).toBeGreaterThan(0);
    expect(tones.reduce((sum, tone) => sum + tone.gain, 0)).toBeLessThan(1);
  }
});

test("sounds are synthesised with Web Audio oscillators, never audio files", () => {
  const started: { type: string; frequency: number }[] = [];
  const param = () => ({ setValueAtTime() {}, exponentialRampToValueAtTime() {} });
  setAudioFactory(() => ({
    currentTime: 1, destination: {} as AudioDestinationNode, state: "running", resume: async () => {},
    createGain: () => ({ gain: param(), connect() {} }) as unknown as GainNode,
    createOscillator: () => { const node = { type: "", frequency: { ...param(), setValueAtTime(value: number) { node.value = value; } }, value: 0, connect() {}, start() { started.push({ type: node.type, frequency: node.value }); }, stop() {} }; return node as unknown as OscillatorNode; },
  }));
  expect(playBoardSound("move")).toBe(true);
  expect(playBoardSound("capture")).toBe(true);
  expect(started).toEqual([...RECIPES.wood.move, ...RECIPES.wood.capture].map(tone => ({ type: tone.type, frequency: tone.frequency })));
  setAudioFactory(() => null);
  expect(playBoardSound("move")).toBe(false);
});

test("promotion picker stacks queen-first from the promotion square toward the centre", () => {
  const moves = Position.fromFen("4k3/P7/8/8/8/8/8/4K3 w - - 0 1").legalMoves().filter((m: Move) => m.from === "a7" && m.to === "a8");
  const white = promotionLayout(moves, "w");
  expect(white.map(c => c.move.promotion)).toEqual(["q", "n", "r", "b"]);
  expect(white.map(c => [c.left, c.top])).toEqual([[0, 0], [0, 12.5], [0, 25], [0, 37.5]]);
  const flipped = promotionLayout(moves, "b");
  expect(flipped.map(c => [c.left, c.top])).toEqual([[87.5, 87.5], [87.5, 75], [87.5, 62.5], [87.5, 50]]);
  const html = renderToStaticMarkup(<PromotionDialog moves={moves} color="w" orientation="w" onChoose={() => {}} />);
  expect(html).toContain('role="dialog"');
  expect(html).not.toContain("<dialog");
  for (const name of ["queen", "knight", "rook", "bishop"]) expect(html).toContain(`aria-label="Promote to ${name}"`);
});

test("pointer positions map into board space", () => {
  expect(clientToBoard(150, 250, { left: 100, top: 200, width: 400, height: 400 })).toEqual({ x: 100, y: 100 });
});

test("coordinates render inside, outside or not at all", () => {
  withBoard({ coordinates: "inside" });
  let html = render();
  expect(html.match(/class="coordinate on-(light|dark)"/g)?.length).toBe(16);
  expect(html).toContain("coords-inside");
  withBoard({ coordinates: "outside" });
  html = render();
  expect(html).not.toContain('class="coordinate');
  expect(html).toContain("coords-outer");
  expect(html).toMatch(/coords-ranks"><span>8<\/span>/);
  expect(render(START_FEN, { orientation: "b" })).toMatch(/coords-files"><span>h<\/span>/);
  withBoard({ coordinates: "off" });
  html = render();
  expect(html).not.toContain('class="coordinate');
  expect(html).not.toContain("coords-outer");
});

test("board theme and piece size come from saved preferences", () => {
  withBoard({ theme: "wood", pieceSize: "small" });
  const html = render();
  expect(html).toContain('data-board-theme="wood"');
  expect(html).toContain('data-piece-size="small"');
  expect(html).toContain('width="80"');
  withBoard({ pieceSize: "large" });
  expect(render()).toContain('width="100" height="100" pointer-events="none"');
});

test("engine best-move arrow follows its toggle and never duplicates a matching arrow", () => {
  const bestMove = { from: "e2" as Square, to: "e4" as Square };
  withBoard({ bestMoveArrow: true });
  expect(render(START_FEN, { bestMove })).toContain('data-shape="e2e4best"');
  expect(render(START_FEN, { bestMove, arrows: [{ from: "e2", to: "e4" }] }).match(/data-shape="e2e4best"/g)?.length).toBe(1);
  withBoard({ bestMoveArrow: false });
  expect(render(START_FEN, { bestMove })).not.toContain('data-shape="e2e4best"');
  expect(render(START_FEN, { bestMove: null })).not.toContain("data-shape");
});

test("threat, last-move and check highlights render; circles draw for same-square arrows", () => {
  const html = render("4k3/8/8/8/8/8/8/4K2R b - - 0 1", {
    check: "e8", lastMove: { uci: "h1h8", san: "Rh8+" },
    arrows: [{ from: "h1", to: "e1", kind: "threat" }, { from: "d4", to: "d4", kind: "green" }],
  });
  expect(html).toContain('class="check-square" fill="url(#');
  expect(html).toContain("radialGradient");
  expect(html.match(/class="last-move"/g)?.length).toBe(2);
  expect(html).toContain('data-shape="h1e1threat"');
  expect(html).toMatch(/<circle data-shape="d4green"/);
});

test("overlay slot renders above the board inside the positioned shell", () => {
  const html = render(START_FEN, { overlay: <div className="explain-badge-layer">badge</div> });
  expect(html.indexOf("explain-badge-layer")).toBeGreaterThan(html.indexOf("</svg>"));
});

test("board settings fields cover every board preference", () => {
  const html = renderToStaticMarkup(<BoardSettingsFields value={original.board} onChange={() => {}} />);
  for (const text of ["Board colours", "Piece size", "Coordinates", "best-move arrow", "Animate piece moves", "Move and capture sounds", "Wood", "Outside the board"]) expect(html).toContain(text);
});

test("Lichess-style shortcuts: Home/End, A and Space; arrows still step one ply", () => {
  const key = (k: string) => ({ key: k, altKey: false, ctrlKey: false, metaKey: false });
  expect(shortcutFor(key("Home"), false, false)).toBe("start");
  expect(shortcutFor(key("End"), false, false)).toBe("end");
  expect(shortcutFor(key("a"), false, false)).toBe("arrows");
  expect(shortcutFor(key(" "), false, false)).toBe("playBest");
  expect(shortcutFor(key("ArrowLeft"), false, false)).toBe("previous");
  expect(shortcutFor(key("ArrowRight"), false, false)).toBe("next");
  expect(shortcutFor(key(" "), true, false)).toBeUndefined();
});

test("the settings page shows one board section with the saved theme selected", () => {
  const html = renderToStaticMarkup(<SettingsPanel settings={settingsSchema.parse({ board: { theme: "coral" } })} saving={false} onSave={async () => true} />);
  expect(html.match(/aria-label="Board colours"/g)).toHaveLength(1);
  expect(html.match(/<input type="radio"[^>]*checked=""[^>]*>/g)).toEqual([expect.stringContaining('value="coral"')]);
});
