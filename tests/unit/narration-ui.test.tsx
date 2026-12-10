import { settingsSchema } from "../../shared/schemas";
import { useSettingsStore } from "../../web/state/settings";
import { settingsApi } from "../../web/api/settings";
import { useStore } from "../../web/state/store";
import { api } from "../../web/api/client";
import { afterEach, expect, spyOn, test } from "bun:test";
import { renderToStaticMarkup } from "react-dom/server";
import { LevelSelect } from "../../web/components/LevelSelect";
import { NarrationPanel } from "../../web/components/NarrationPanel";
import { Board } from "../../web/components/board/Board";
import { Position } from "../../server/chess/position";
import { START_FEN } from "../../shared/constants";
test("level selector and narration actions are labelled and played-move action is conditional", () => {
  const select = renderToStaticMarkup(<LevelSelect value="intermediate" onChange={() => {}} />);
  expect(select).toContain('aria-label="Explanation level"'); expect(select).toContain('value="intermediate" selected');
  const props = { fen: START_FEN, disabled: false, onHighlight: () => {} };
  const empty = renderToStaticMarkup(<NarrationPanel {...props} />);
  expect(empty).toContain("Explain this position"); expect(empty).toContain("What is threatened?"); expect(empty).not.toContain("Why was my move bad?");
  expect(renderToStaticMarkup(<NarrationPanel {...props} played={{ fen: START_FEN, move: "e2e4" }} />)).toContain("Why was my move bad?");
  expect(renderToStaticMarkup(<NarrationPanel {...props} disabled />)).toContain('disabled=""');
});
test("claim squares and arrows render on the server-described board", () => {
  const p = Position.fromStrictFen(START_FEN).view();
  const html = renderToStaticMarkup(<Board board={p.board} legalMoves={p.legalMoves} turn={p.turn} orientation="w" interactive highlights={["e2", "e4"]} arrows={[{ from: "e2", to: "e4" }]} onMove={() => {}} />);
  expect(html.match(/class="selected-square"/g)?.length).toBe(2); expect(html).toContain('marker-end="url(#');
});

test("review narration reuses the level and verified-claim panel with a move-specific action", () => {
  const html = renderToStaticMarkup(<NarrationPanel fen={START_FEN} disabled={false} review={{ id: "review", ply: 1 }} onHighlight={() => {}} />);
  expect(html).toContain("Explain this move"); expect(html).not.toContain("Explain this position"); expect(html).not.toContain("What is threatened?");
  expect(html).toContain('aria-label="Explanation level"'); expect(html).toContain('aria-label="Verified claims"');
  expect(renderToStaticMarkup(<NarrationPanel fen={undefined} disabled review={{ id: "review", ply: 0 }} onHighlight={() => {}} />)).toContain('disabled=""');
});

const originalSettings = useSettingsStore.getState().settings;
const restore: { mockRestore(): void }[] = [];
afterEach(() => { for (const mock of restore.splice(0)) mock.mockRestore(); useSettingsStore.setState({ settings: originalSettings, loaded: false, saving: false, error: null }); useStore.getState().stopAnalysis(); });

for (const level of ["beginner", "intermediate", "advanced"] as const) test(`saved ${level} survives position changes and settings reload`, async () => {
  let persisted = { ...originalSettings };
  restore.push(spyOn(settingsApi, "update").mockImplementation(async patch => persisted = settingsSchema.parse({ ...persisted, ...patch })), spyOn(settingsApi, "get").mockImplementation(async () => persisted), spyOn(settingsApi, "models").mockResolvedValue([]));
  await useSettingsStore.getState().load();
  expect(await useSettingsStore.getState().save({ defaultLevel: level })).toBe(true);
  const check = (html: string) => expect(html).toContain(`value="${level}" selected=""`);
  const first = Position.fromStrictFen(START_FEN), second = first.play("e2e4");
  const move = first.legalMoves().find(move => move.uci === "e2e4")!;
  restore.push(spyOn(api, "position").mockResolvedValue({ ...second.view(), history: [{ uci: move.uci, san: move.san, fen: second.fen() }] }));
  useStore.setState({ view: first.view(), initialFen: START_FEN, history: [], cursor: 0 });
  check(renderToStaticMarkup(<LevelSelect value={useSettingsStore.getState().settings.defaultLevel} onChange={() => {}} />));
  await useStore.getState().playMove("e2e4");
  expect(useStore.getState().view?.fen).toBe(second.fen());
  expect(useSettingsStore.getState().settings.defaultLevel).toBe(level);
  useSettingsStore.setState({ settings: originalSettings, loaded: false });
  await useSettingsStore.getState().load();
  check(renderToStaticMarkup(<LevelSelect value={useSettingsStore.getState().settings.defaultLevel} onChange={() => {}} />));
  expect(persisted.defaultLevel).toBe(level);
});
