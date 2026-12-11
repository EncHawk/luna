import { expect, test } from "bun:test";
import { renderToStaticMarkup } from "react-dom/server";
import { evidencePacketSchema, moveRefSchema, settingsSchema, settingsUpdateSchema } from "../../shared/schemas";
import type { ExplainRequest, MoveRef, NarrationEvent } from "../../shared/types";
import type { Analyzer } from "../../server/engine/analyze";
import { explain } from "../../server/http/handlers/explain";
import { readSse } from "../../web/api/stream";
import { Position } from "../../server/chess/position";
import { selectClaims } from "../../server/narrator/claims";
import { verifyClaims, postCheck } from "../../server/narrator/verify";
import { verificationContext } from "../../server/facts/narration";
import { levels, renderTemplateNarration, wordCount } from "../../server/narrator/levels";
import { buildMoveRefs, moveTokens } from "../../server/narrator/move-refs";
import { prefix } from "../../server/narrator/prompts";
import { Narrator } from "../../server/narrator/explain";
import { MoveText } from "../../web/components/MoveText";
import { NarrationSpeech, speechSentences, spokenSan } from "../../web/hooks/narrationSpeech";
import cases from "../fixtures/evidence-cases.json";
const packets = await Promise.all(cases.map(async c => evidencePacketSchema.parse(await Bun.file(new URL(`../fixtures/evidence/${c.id}.json`, import.meta.url)).json())));
const root = packets[0]!;
function request(packet = root, level: ExplainRequest["level"] = "intermediate"): ExplainRequest { return { fen: packet.position.fen, ...(packet.playedMove ? { move: packet.playedMove.move.uci } : {}), type: "why_mistake", level }; }
function narration(packet = root, level: ExplainRequest["level"] = "intermediate") {
  const req = request(packet, level), claims = verifyClaims(selectClaims(packet, req), verificationContext(packet));
  return { text: renderTemplateNarration(packet, level, claims, req), claims };
}
for (const level of ["beginner", "intermediate", "advanced"] as const) test(`talk-aloud ${level} names move, purpose, concrete reply and better move in order`, () => {
  const { text, claims } = narration(root, level), played = root.playedMove!;
  expect(text).toStartWith(`You played ${played.move.san}.`);
  expect(text).toMatch(/(?:immediate idea|You bring|idea is)/);
  expect(text).toContain(`Look at the reply: Black plays ${played.facts.refutation!.move.san}`);
  expect(text).toContain(`Instead, try ${root.lines[0]!.move.san}`);
  expect(text.indexOf("Instead, try")).toBeGreaterThan(text.indexOf("Look at the reply"));
  expect(wordCount(text)).toBeLessThanOrEqual(levels[level].words);
  expect(postCheck(text, root, claims)).toEqual({ ok: true, flagged: [] });
  expect(prefix(level)[0]!.content).toContain("thinking aloud");
});
test("all template move occurrences have exact UTF-16 offsets, legal evidence suffixes and stable IDs", () => {
  for (const packet of packets) for (const level of ["beginner", "intermediate", "advanced"] as const) {
    const { text } = narration(packet, level), { moveRefs, unsupported } = buildMoveRefs(text, packet);
    expect(unsupported).toEqual([]);
    for (const ref of moveRefs) {
      moveRefSchema.parse(ref); expect(text.slice(ref.start, ref.end)).toBe(ref.san);
      let p = Position.fromStrictFen(ref.fenBefore);
      for (const [i, uci] of ref.line.entries()) { expect(p.legalMoves().find(m => m.uci === uci)?.san).toBe(ref.lineSan[i]); p = p.play(uci); }
    }
    expect(buildMoveRefs(text, packet).moveRefs).toEqual(moveRefs);
  }
});
test("played ref includes the concrete refutation; repeated occurrences are distinct and root correctly", () => {
  const played = root.playedMove!, best = root.lines[0]!;
  const text = `♟ You played ${played.move.san}. Instead, try ${best.move.san}. Then try ${best.move.san}.`;
  const { moveRefs } = buildMoveRefs(text, root);
  expect(moveRefs[0]!.start).toBe(text.indexOf(played.move.san));
  expect(moveRefs[0]!.line).toEqual([played.move.uci, ...played.facts.refutation!.pvUci]);
  expect(moveRefs[1]!.role).toBe("better"); expect(moveRefs[1]!.fenBefore).toBe(root.position.fen);
  expect(moveRefs[1]!.id).not.toBe(moveRefs[2]!.id);
  expect(moveTokens("A knight on e4 guards the pawn on d6.")).toHaveLength(0);
  expect(buildMoveRefs("Try Qh9.", root).moveRefs).toHaveLength(0);
});
test("a repeated reply SAN stays rooted in the previously narrated line", () => {
  const best = root.lines[0]!;
  const text = `Let's start with ${best.pvSan[0]}. Look at the reply: Black plays ${best.pvSan[1]}, moving the pawn.`;
  const { moveRefs } = buildMoveRefs(text, root);
  expect(moveRefs[0]!.role).toBe("better");
  expect(moveRefs[1]!.fenBefore).toBe(Position.fromStrictFen(root.position.fen).play(best.pvUci[0]!).fen());
  expect(moveRefs[1]!.line).toEqual(best.pvUci.slice(1));
});
test("new purpose and outcome assertions must match replayed facts", () => {
  const { text, claims } = narration();
  expect(postCheck(text, root, claims).ok).toBe(true);
  for (const text of ["The idea is to win a queen.", "You have lost 99 pawns of material.", `Then: Black plays ${root.playedMove!.facts.refutation!.move.san}, capturing the queen.`, "You attack the king because it wins material."]) expect(postCheck(text, root, claims).ok).toBe(false);
});
test("refs precede verified tokens and are repeated on done and cache hits", async () => {
  const runtime = { state: "template" as const, modelHash: "none", loadMs: 0, peakMemoryBytes: null, async ensureReady() {}, async *generate() {}, async stop() {} };
  const narrator = new Narrator({ NARRATOR_MODE: "template", NARRATOR_MAX_TOKENS: 220, NARRATOR_TEMPERATURE: 0 }, runtime, verificationContext);
  for (let attempt = 0; attempt < 2; attempt++) {
    const events: NarrationEvent[] = []; for await (const e of narrator.explain(root, request(), new AbortController().signal)) events.push(e);
    const refEvent = events.find(e => e.event === "move_refs")!, done = events.find(e => e.event === "done")!;
    expect(events.indexOf(refEvent)).toBeLessThan(events.findIndex(e => e.event === "token"));
    if (done.event !== "done" || refEvent.event !== "move_refs") throw new Error("Missing result");
    expect(done.data.moveRefs).toEqual(refEvent.data.moveRefs); expect(done.data.cached).toBe(attempt === 1);
    expect(done.data.text).toStartWith("You played");
  }
});
test("move markup is keyboard focusable, highlighted and carries the contract ID", () => {
  const { text } = narration(), { moveRefs } = buildMoveRefs(text, root);
  const html = renderToStaticMarkup(<MoveText text={text} moveRefs={moveRefs} activeMoveIds={[moveRefs[0]!.id]} />);
  expect(html).toContain('data-move-ref="move-1"'); expect(html).toContain('tabindex="0"'); expect(html).toContain('class="narration-move speaking"');
});
test("speech holds incomplete sentences and speaks SAN in words", () => {
  expect(speechSentences("You played e4. Then the", false).map(s => s.text)).toEqual(["You played e4."]);
  expect(speechSentences("You played e4.", false)).toEqual([]);
  expect(speechSentences("You played e4.", true)[0]!.text).toBe("You played e4.");
  expect(spokenSan("Nxf5+")).toBe("knight  takes f 5, check"); expect(spokenSan("O-O-O")).toBe("castle queenside");
});
function voiceHarness(voices = [{ localService: true, lang: "en-US" }]) {
  const utterances: SpeechSynthesisUtterance[] = [], sentences: MoveRef[][] = [], states: boolean[] = [];
  let cancels = 0, errors = 0;
  const synth = { getVoices: () => voices, speak: (u: SpeechSynthesisUtterance) => utterances.push(u), cancel: () => { cancels++; } } as unknown as SpeechSynthesis;
  const player = new NarrationSpeech(synth, text => ({ text }) as SpeechSynthesisUtterance, refs => sentences.push(refs), state => states.push(state), () => errors++);
  return { player, utterances, sentences, states, get cancels() { return cancels; }, get errors() { return errors; } };
}
test("speech streams exactly once, highlights move sentences and cancels stale callbacks", () => {
  const h = voiceHarness(), text = `You played ${root.playedMove!.move.san}. Then think.`, refs = buildMoveRefs(text, root).moveRefs;
  h.player.start(); h.player.append(text.slice(0, -3), refs, false); expect(h.utterances).toHaveLength(1);
  h.utterances[0]!.onstart?.({} as SpeechSynthesisEvent); expect(h.sentences.at(-1)).toEqual([refs[0]!]);
  h.player.append(text, refs, true); h.player.append(text, refs, true); expect(h.utterances).toHaveLength(1);
  h.utterances[0]!.onend?.({} as SpeechSynthesisEvent); expect(h.utterances).toHaveLength(2);
  h.player.stop(); expect(h.cancels).toBe(1); expect(h.sentences.at(-1)).toEqual([]);
  h.utterances[1]!.onend?.({} as SpeechSynthesisEvent); expect(h.utterances).toHaveLength(2);
  expect(h.states.at(-1)).toBe(false);
});
test("no local voice fails gracefully and never selects a network voice", () => {
  const h = voiceHarness([{ localService: false, lang: "en-US" }]); h.player.start(); h.player.append("Think first.", [], true);
  expect(h.utterances).toHaveLength(0); expect(h.errors).toBe(1); expect(h.states.at(-1)).toBe(false);
  expect(settingsSchema.parse({}).autoSpeak).toBe(false); expect(settingsUpdateSchema.parse({ autoSpeak: true })).toEqual({ autoSpeak: true });
});
test("Train and Socratic Read actions reuse the guarded badge trigger", async () => {
  for (const page of ["TrainPage", "SocraticPage"]) {
    const source = await Bun.file(new URL(`../../web/pages/${page}.tsx`, import.meta.url)).text();
    expect(source).toContain("const explain = () => explainFromBadge(setOpenTab)");
    expect(source).not.toContain('document.querySelector<HTMLButtonElement>');
  }
  const panel = await Bun.file(new URL("../../web/components/NarrationPanel.tsx", import.meta.url)).text();
  expect(panel).toContain("preferences.saving || pending.current");
  expect(panel).not.toContain("if (socratic) void start()");
});

test("played-move HTTP explanation analyzes the original FEN before the after-position", async () => {
  const fens: string[] = [], played = root.playedMove!.move;
  const analyzer = {
    pool: { engines: [{ options: { threads: 1 } }] },
    async analyze(fen: string) {
      fens.push(fen); const p = Position.fromStrictFen(fen), move = p.legalMoves()[0]!;
      const score = { cp: 0, mate: null, winPct: fen === root.position.fen ? 65 : 35 };
      return { fen, depth: 8, multipv: 1, engine: "test", terminal: null, winner: null, score, evidence: null,
        lines: [{ rank: 1, move, score, depth: 8, pvUci: [move.uci], pvSan: [move.san] }] };
    },
  } as unknown as Analyzer;
  const runtime = { state: "template" as const, modelHash: "none", loadMs: 0, peakMemoryBytes: null, async ensureReady() {}, async *generate() {}, async stop() {} };
  const narrator = new Narrator({ NARRATOR_MODE: "template", NARRATOR_MAX_TOKENS: 220, NARRATOR_TEMPERATURE: 0 }, runtime, verificationContext);
  const response = await explain(new Request("http://localhost/api/explain", { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify(request()) }), analyzer, narrator);
  const events = []; for await (const e of readSse(response)) events.push(e);
  expect(events.some(e => e.event === "error")).toBe(false);
  expect(fens[0]).toBe(root.position.fen); expect(fens[1]).toBe(Position.fromStrictFen(root.position.fen).play(played.uci).fen());
  const done = JSON.parse(events.find(e => e.event === "done")!.data);
  expect(done.text).toContain(`You played ${played.san}`); expect(done.moveRefs[0].role).toBe("played");
});
