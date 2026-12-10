import { afterEach, expect, spyOn, test } from "bun:test";
import { renderToStaticMarkup } from "react-dom/server";
import { evidencePacketSchema } from "../../shared/schemas";
import { EvidenceDrawer } from "../../web/components/EvidenceDrawer";
import { useStore } from "../../web/state/store";
import { api, ApiFailure } from "../../web/api/client";
import { Position } from "../../server/chess/position";
import golden from "../fixtures/evidence/01-start.json";
const packet = evidencePacketSchema.parse(golden);
const mocks: { mockRestore(): void }[] = [];
afterEach(() => { useStore.getState().closeEvidence(); useStore.getState().stopAnalysis(); for (const mock of mocks.splice(0)) mock.mockRestore(); });
function position() { useStore.setState({ view: Position.fromStrictFen(packet.position.fen).view() }); }
test("drawer renders an accessible toggle, loading, retry, facts, skip reasons and raw packet", () => {
  const render = (state: Parameters<typeof EvidenceDrawer>[0]["state"]) => renderToStaticMarkup(<EvidenceDrawer state={state} disabled={false} onOpen={() => {}} onClose={() => {}} />);
  const closed = render({ open: false, status: "idle", packet: null, error: null });
  expect(closed).toContain('aria-expanded="false"'); expect(closed).toContain("Show evidence");
  expect(render({ open: true, status: "loading", packet: null, error: null })).toContain("Computing facts and threat probes");
  expect(render({ open: true, status: "error", packet: null, error: "engine_unavailable" })).toContain("Retry evidence");
  const loaded = render({ open: true, status: "done", packet, error: null });
  expect(loaded).toContain("White facts"); expect(loaded).toContain("Black facts"); expect(loaded).toContain("Raw evidence packet");
  expect(loaded).toContain("evidence.v1"); expect(loaded).toContain("Hide evidence"); expect(loaded).toContain('aria-controls="evidence-drawer"');
  const checked = evidencePacketSchema.parse({ ...packet, threats: { ...packet.threats, threatBefore: { kind: "before", skipped: "in_check", real: false } } });
  expect(render({ open: true, status: "done", packet: checked, error: null })).toContain("Skipped (in check)");
});
test("evidence client validates the shared packet contract and request", async () => {
  const mock = spyOn(globalThis, "fetch").mockResolvedValue(new Response(JSON.stringify(packet))); mocks.push(mock);
  expect(await api.evidence({ fen: packet.position.fen })).toEqual(packet);
  expect(JSON.parse(mock.mock.calls[0]![1]!.body as string)).toEqual({ fen: packet.position.fen });
  mock.mockResolvedValueOnce(new Response('{"position":{}}'));
  await expect(api.evidence({ fen: packet.position.fen })).rejects.toThrow();
});
test("closing or changing position aborts evidence requests and suppresses late results", async () => {
  position(); let signal: AbortSignal | undefined, finish!: (value: typeof packet) => void;
  mocks.push(spyOn(api, "evidence").mockImplementation((_, current) => { signal = current; return new Promise(resolve => { finish = resolve; }); }));
  const pending = useStore.getState().showEvidence();
  expect(useStore.getState().evidence.status).toBe("loading");
  useStore.getState().closeEvidence(); expect(signal?.aborted).toBe(true);
  finish(packet); await pending; expect(useStore.getState().evidence.packet).toBeNull();
  const stale = useStore.getState().showEvidence();
  mocks.push(spyOn(api, "position").mockResolvedValue(Position.fromStrictFen(packet.position.fen).view()));
  await useStore.getState().reset(); expect(signal?.aborted).toBe(true);
  finish(packet); await stale; expect(useStore.getState().evidence.open).toBe(false);
});
test("failed evidence exposes a retry state and superseded requests cannot replace new data", async () => {
  position(); const mock = spyOn(api, "evidence"); mocks.push(mock);
  mock.mockRejectedValueOnce(new ApiFailure("engine_unavailable", "Stockfish offline"));
  await useStore.getState().showEvidence(); expect(useStore.getState().evidence.error).toContain("engine_unavailable");
  let finish!: (value: typeof packet) => void, old: AbortSignal | undefined;
  mock.mockImplementationOnce((_, signal) => { old = signal; return new Promise(resolve => { finish = resolve; }); });
  const stale = useStore.getState().showEvidence();
  mock.mockResolvedValueOnce(packet); await useStore.getState().showEvidence();
  expect(old?.aborted).toBe(true); expect(useStore.getState().evidence.packet).toEqual(packet);
  finish({ ...packet, meta: { ...packet.meta, depth: 2 } }); await stale;
  expect(useStore.getState().evidence.packet?.meta.depth).toBe(18);
});

test("entering a PV preview closes evidence for the main board", async () => {
  position(); useStore.setState({ evidence: { open: true, status: "done", packet, error: null } });
  const p = Position.fromStrictFen(packet.position.fen), move = p.legalMoves()[0]!;
  mocks.push(spyOn(api, "position").mockResolvedValue(p.play(move.uci).view()));
  await useStore.getState().enterPreview({ rank: 1, move, depth: 18, score: packet.eval!, pvUci: [move.uci], pvSan: [move.san] });
  expect(useStore.getState().evidence.open).toBe(false); useStore.getState().exitPreview();
});
