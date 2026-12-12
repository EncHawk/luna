import { afterEach, expect, spyOn, test } from "bun:test";
import { renderToStaticMarkup } from "react-dom/server";
import { settingsSchema } from "../../shared/schemas";
import type { Settings } from "../../shared/types";
import { shortcutFor } from "../../web/hooks/shortcuts";
import { boardOrientation, useSettingsStore } from "../../web/state/settings";
import { applyFlip, baseOrientation, useFlipStore } from "../../web/state/orientation";
import { settingsApi } from "../../web/api/settings";
import { SettingsPanel } from "../../web/components/SettingsPanel";
import { Board } from "../../web/components/board/Board";
import { ThreatToggle } from "../../web/components/ThreatToggle";
import { Position } from "../../server/chess/position";
import { START_FEN } from "../../shared/constants";
const defaults = settingsSchema.parse({}), mocks: { mockRestore(): void }[] = [];
afterEach(() => { for (const mock of mocks.splice(0)) mock.mockRestore(); useSettingsStore.setState({ settings: defaults, models: [], loading: false, saving: false, loaded: false, error: null, message: "" }); });
const key = (key: string, overrides = {}) => ({ key, altKey: false, ctrlKey: false, metaKey: false, ...overrides });
for (const [input, action] of [["ArrowLeft", "previous"], ["ArrowRight", "next"], ["ArrowUp", "start"], ["ArrowDown", "end"], ["f", "flip"], ["F", "flip"], ["E", "engine"], ["x", "explain"], ["T", "threat"], ["/", "fen"], ["Escape", "escape"]] as const) test(`shortcut ${input} resolves to ${action}`, () => expect(shortcutFor(key(input!), false, false)).toBe(action));
test("shortcuts respect typing, modal focus, browser modifiers and unknown keys", () => {
  for (const input of ["ArrowLeft", "ArrowRight", "f", "e", "x", "t", "/"]) expect(shortcutFor(key(input), true, false)).toBeUndefined();
  expect(shortcutFor(key("Escape"), true, false)).toBe("escape");
  for (const input of ["Escape", "f", "/"]) expect(shortcutFor(key(input), false, true)).toBeUndefined();
  for (const modifier of ["ctrlKey", "metaKey", "altKey"]) expect(shortcutFor(key("f", { [modifier]: true }), false, false)).toBeUndefined();
  expect(shortcutFor(key("Enter"), false, false)).toBeUndefined();
});
test("orientation is decided once per context, never by the move, and saved 'auto' migrates to White", () => {
  expect(boardOrientation("w")).toBe("w"); expect(boardOrientation("b")).toBe("b"); expect(boardOrientation("w", true)).toBe("b");
  for (const turn of ["w", "b"] as const) {
    expect(baseOrientation("analyze", { preference: "w", turn })).toBe("w");
    expect(baseOrientation("review", { side: "b", turn })).toBe("b"); expect(baseOrientation("review", { turn })).toBe("w");
    expect(baseOrientation("quiz", { turn })).toBe(turn);
  }
  expect(applyFlip("w", true)).toBe("b"); expect(applyFlip("b", false)).toBe("b");
  expect(settingsSchema.parse({}).orientation).toBe("w"); expect(settingsSchema.parse({ orientation: "auto" }).orientation).toBe("w");
  useFlipStore.getState().flip("review"); expect(useFlipStore.getState().flipped).toMatchObject({ review: true, analyze: false, quiz: false }); useFlipStore.getState().flip("review");
});
test("making moves never changes the board orientation in any context, flipped or not", () => {
  let position = Position.fromStrictFen(START_FEN);
  const quizTurn = position.turn; // quiz orientation is fixed from the quiz position, not the live turn
  const expected = { analyze: "w", review: "b", quiz: quizTurn } as const;
  for (const uci of ["e2e4", "e7e5", "g1f3", "b8c6", "f1b5", "a7a6"]) {
    position = position.play(uci);
    expect(baseOrientation("analyze", { preference: "w", turn: position.turn })).toBe(expected.analyze);
    expect(baseOrientation("review", { side: "b", turn: position.turn })).toBe(expected.review);
    expect(baseOrientation("quiz", { turn: quizTurn })).toBe(expected.quiz);
    for (const context of ["analyze", "review", "quiz"] as const) expect(applyFlip(expected[context], true)).not.toBe(expected[context]);
  }
  useFlipStore.getState().flip("analyze");
  for (const _ of [1, 2, 3]) { position = position.play(position.view().legalMoves[0]!.uci); expect(applyFlip(baseOrientation("analyze", { preference: "w", turn: position.turn }), useFlipStore.getState().flipped.analyze)).toBe("b"); }
  useFlipStore.getState().flip("analyze");
});
test("settings API uses PUT and validates responses; a failed save preserves the confirmed state", async () => {
  const fetcher = spyOn(globalThis, "fetch").mockResolvedValue(new Response(JSON.stringify({ ...defaults, theme: "dark" }))); mocks.push(fetcher);
  expect(await settingsApi.update({ theme: "dark" })).toMatchObject({ theme: "dark" }); expect(fetcher.mock.calls[0]![1]).toMatchObject({ method: "PUT", body: '{"theme":"dark"}' });
  const update = spyOn(settingsApi, "update").mockRejectedValue(new Error("Storage unavailable")); mocks.push(update);
  expect(await useSettingsStore.getState().save({ theme: "dark" })).toBe(false); expect(useSettingsStore.getState().settings.theme).toBe("system"); expect(useSettingsStore.getState().error).toBe("Storage unavailable"); expect(useSettingsStore.getState().saving).toBe(false);
  update.mockResolvedValue({ ...defaults, theme: "dark" }); expect(await useSettingsStore.getState().save({ theme: "dark" })).toBe(true); expect(useSettingsStore.getState().message).toBe("Settings saved.");
});
test("a late settings load cannot overwrite a newer successful save", async () => {
  let resolve!: (value: Settings) => void;
  mocks.push(spyOn(settingsApi, "get").mockImplementation(() => new Promise(r => { resolve = r; })), spyOn(settingsApi, "models").mockResolvedValue([]), spyOn(settingsApi, "update").mockResolvedValue({ ...defaults, depth: 24 }));
  const loading = useSettingsStore.getState().load(); await useSettingsStore.getState().save({ depth: 24 }); resolve(defaults); await loading; expect(useSettingsStore.getState().settings.depth).toBe(24);
});
test("Settings exposes all preferences, local model availability and the Maia installation section", () => {
  const html = renderToStaticMarkup(<SettingsPanel settings={defaults} models={[{ file: "small.gguf", name: "Small", sizeBytes: 1000000000, installed: true, minLlamaCpp: "b8110", license: "test" }, { file: "large.gguf", name: "Large", sizeBytes: 2000000000, installed: false, minLlamaCpp: "b8110", license: "test" }]} saving={false} onSave={async () => true} />);
  for (const label of ["Default explanation level", "Analysis depth", "Candidate lines", "Review depth", "Show opponent threat", "Narrator mode", "Local model file", "Board orientation", "Theme", "Human rating"]) expect(html).toContain(label);
  expect(html).toContain('value="large.gguf" disabled'); expect(html).toContain("LC0_PATH"); expect(html).toContain("install/import one in Narrator models");
});
test("board tab stops are the movable pieces, every square is labelled and threat status is explicit", () => {
  const view = Position.fromStrictFen(START_FEN).view();
  const html = renderToStaticMarkup(<Board board={view.board} legalMoves={view.legalMoves} turn={view.turn} orientation="w" interactive onMove={() => {}} />);
  expect(html.match(/tabindex="0"/g)).toHaveLength(new Set(view.legalMoves.map(m => m.from)).size); expect(html).not.toContain("onkeydown"); expect(html).toContain('aria-label="a1 white rook"'); expect(html.match(/role="button"/g)).toHaveLength(64);
  const threat = renderToStaticMarkup(<ThreatToggle enabled toggle={() => {}} probe={{ kind: "before", real: false, skipped: "in_check" }} loading={false} error="" />);
  expect(threat).toContain('aria-pressed="true"'); expect(threat).toContain("in check"); expect(threat).toContain('aria-keyshortcuts="T"');
});
function luminance(hex: string) {
  const channels = [1, 3, 5].map(i => parseInt(hex.slice(i, i + 2), 16) / 255).map(c => c <= .04045 ? c / 12.92 : ((c + .055) / 1.055) ** 2.4);
  return .2126 * channels[0]! + .7152 * channels[1]! + .0722 * channels[2]!;
}
function contrast(a: string, b: string) { const values = [luminance(a), luminance(b)].sort((a,b) => b-a); return (values[0]! + .05) / (values[1]! + .05); }
test("both theme palettes meet 4.5:1 for text, muted text, primary buttons and error messages", async () => {
  const css = await Bun.file(new URL("../../web/styles/tokens.css", import.meta.url)).text();
  const blocks = [css.match(/:root \{([^}]+)/)![1]!, css.match(/:root\[data-theme="dark"\] \{([^}]+)/)![1]!];
  for (const block of blocks) {
    const colors = Object.fromEntries([...block.matchAll(/--([a-z-]+):\s*(#[a-f0-9]{3,6})/g)].map(m => [m[1]!, m[2]!.length === 4 ? '#' + [...m[2]!.slice(1)].map(c => c+c).join('') : m[2]!]));
    for (const [fg, bg] of [["text", "bg"], ["text", "panel"], ["muted", "panel"], ["accent-text", "accent"], ["error", "panel"]]) expect(contrast(colors[fg!]!, colors[bg!]!)).toBeGreaterThanOrEqual(4.5);
  }
});
