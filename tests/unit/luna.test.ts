import { expect, test } from "bun:test";
import { evidencePacketSchema } from "../../shared/schemas";
import { lunaRequestSchema, type LunaEvent } from "../../shared/luna";
import type { ChatMessage, GenerationOptions, ModelRuntime } from "../../server/narrator/client";
import { LunaInsights } from "../../server/insights/luna";
import { INSIGHTS_SYSTEM, renderInsightPrompt } from "../../server/insights/features";
import * as finetune from "../../finetune/insights/features";

const start = evidencePacketSchema.parse(await Bun.file(new URL("../fixtures/evidence/01-start.json", import.meta.url)).json());

/** Scripted stand-in for the local Ollama Luna model: one reply per call, prompts recorded. */
class FakeLuna implements ModelRuntime {
  state = "idle"; modelHash = "fake"; modelFile = "Fake Luna"; loadMs = 0; peakMemoryBytes = null;
  prompts: { messages: ChatMessage[]; options: GenerationOptions }[] = [];
  constructor(private replies: string[]) {}
  async ensureReady() { this.state = "ready"; }
  async *generate(messages: ChatMessage[], options: GenerationOptions) {
    this.prompts.push({ messages, options });
    for (const word of (this.replies.shift() ?? "").split(/(?<= )/)) yield word;
  }
  async stop() {}
}
const run = async (luna: LunaInsights, history: Parameters<LunaInsights["talk"]>[1] = []) => {
  const events: LunaEvent[] = [];
  for await (const e of luna.talk(luna.brief("k", start, null, 1900), history, new AbortController().signal)) events.push(e);
  return { events, done: events.find(e => e.event === "done")!.data as Extract<LunaEvent, { event: "done" }>["data"] };
};
const GOOD = "The position is roughly equal, and White can start calmly. a3 is a quiet first move that keeps every option open, and Black answers with a5. a4 is a similar idea, while Na3 develops the knight to the rim. None of these moves changes the balance, so White can choose freely and play for a slow game.";

test("the app renders the exact prompt Luna was fine-tuned on", () => {
  const live = new LunaInsights(new FakeLuna([])).brief("k", start, null, 1900).messages;
  expect(live[0]!.content).toBe(`insights.v1\n${INSIGHTS_SYSTEM}`);
  expect(live[1]!.content).toContain("Main line: 1. a3 a5 2. Ra2");
  expect(live[1]!.content).not.toContain("What players rated");
  // The dataset pipeline re-exports the very same renderer.
  expect(finetune.renderInsightPrompt).toBe(renderInsightPrompt);
});

test("a checked insight streams, links every named move and opens the hover board at the right position", async () => {
  const fake = new FakeLuna([GOOD]), { events, done } = await run(new LunaInsights(fake));
  expect(events.map(e => e.event)).toEqual(expect.arrayContaining(["brief", "token", "done"]));
  expect(done.check).toEqual({ ok: true, reasons: [] });
  expect(done.kind).toBe("insight");
  const refs = done.moveRefs.map(r => [r.san, done.text.slice(r.start, r.end), r.fenBefore.split(" ")[1]]);
  expect(refs).toEqual([["a3", "a3", "w"], ["a5", "a5", "b"], ["a4", "a4", "w"], ["Na3", "Na3", "w"]]);
  expect(new Set(done.moveRefs.map(r => r.id)).size).toBe(done.moveRefs.length);
});

test("a failed check gets one retry and the better answer is kept", async () => {
  const bad = "Stockfish says Nf3 wins at once.";
  const fake = new FakeLuna([bad, GOOD]), { events, done } = await run(new LunaInsights(fake));
  expect(events.some(e => e.event === "retry")).toBe(true);
  expect(fake.prompts[1]!.options.temperature).toBeGreaterThan(fake.prompts[0]!.options.temperature);
  expect(done.text).toBe(GOOD);
});

test("an answer that never passes is still Luna's, flagged with the checker's reasons", async () => {
  const { done } = await run(new LunaInsights(new FakeLuna(["Nf3 wins.", "Nf3 wins."])));
  expect(done.text).toBe("Nf3 wins.");
  expect(done.check.ok).toBe(false);
  expect(done.check.reasons.join(" ")).toContain("move Nf3 is not in the lines");
});

test("follow-up questions continue the conversation and skip the insight-only rules", async () => {
  const fake = new FakeLuna(["Na3 puts the knight on the rim, so a3 is calmer."]);
  const { done } = await run(new LunaInsights(fake), [{ role: "assistant", content: GOOD }, { role: "user", content: "Why not Na3?" }]);
  const sent = fake.prompts[0]!.messages;
  expect(sent.map(m => m.role)).toEqual(["system", "user", "assistant", "user"]);
  expect(sent.at(-1)!.content).toBe("Why not Na3?");
  expect(done.kind).toBe("reply");
  expect(done.check).toEqual({ ok: true, reasons: [] });
  expect(done.moveRefs.map(r => r.san)).toEqual(["Na3", "a3"]);
});

test("bare pawn pushes in a list link, locations do not", () => {
  const luna = new LunaInsights(new FakeLuna([]));
  const brief = luna.brief("k", start, null, 1900);
  const refs = luna.moveRefs("Na3 and a4 are both fine. The pawn on a3 would block the knight.", brief);
  expect(refs.map(r => r.san)).toEqual(["Na3", "a4"]);
});

test("the request contract keeps conversations well formed", () => {
  const fen = start.position.fen;
  expect(lunaRequestSchema.safeParse({ fen }).success).toBe(true);
  expect(lunaRequestSchema.safeParse({ fen, history: [{ role: "assistant", content: "x" }, { role: "user", content: "why?" }] }).success).toBe(true);
  expect(lunaRequestSchema.safeParse({ fen, history: [{ role: "user", content: "why?" }] }).success).toBe(true);
  expect(lunaRequestSchema.safeParse({ fen, history: [{ role: "user", content: "a" }, { role: "user", content: "b" }] }).success).toBe(false);
  expect(lunaRequestSchema.safeParse({ fen, history: [{ role: "assistant", content: "x" }] }).success).toBe(false);
  expect(lunaRequestSchema.safeParse({ fen, rating: 2000 }).success).toBe(false);
});

test("a question that names moves is answered from the position they reach", async () => {
  const { questionLine } = await import("../../server/insights/questions");
  const sicilian = "rnbqkbnr/pp2pppp/3p4/8/3pP3/5N2/PPP2PPP/RNBQKB1R w KQkq - 0 4";
  const asked = questionLine(sicilian, "after Bc4 isnt there Nxe4 for black ??")!;
  expect(asked.label).toBe("4. Bc4");
  expect(asked.skipped).toEqual(["Nxe4"]);
  expect(asked.fen.split(" ")[1]).toBe("b");
  expect(questionLine(sicilian, "What if Bc4 Nf6 and then Nc3?")!.label).toBe("4. Bc4 Nf6 5. Nc3");
  // Locations, lowercase pieces and illegal first moves are not moves to play.
  expect(questionLine(sicilian, "why is the pawn on d4 weak?")).toBeNull();
  expect(questionLine(sicilian, "what about bc4?")).toBeNull();
  expect(questionLine(sicilian, "What's the plan here?")).toBeNull();
});

test("an open follow-up that repeats an earlier answer is retried, then flagged instead of shown twice", async () => {
  const fake = new FakeLuna([GOOD, GOOD]);
  const { events, done } = await run(new LunaInsights(fake), [{ role: "assistant", content: GOOD }, { role: "user", content: "What's the plan?" }]);
  expect(events.find(e => e.event === "retry")?.data).toEqual({ attempt: 2, reasons: ["repeats an earlier answer"] });
  expect(fake.prompts[1]!.options.temperature).toBe(0.8);
  expect(done.repeat).toBe(true);
  const fresh = new FakeLuna([GOOD, "White can expand with a4 and Na3 later, keeping the position calm."]);
  const second = await run(new LunaInsights(fresh), [{ role: "assistant", content: GOOD }, { role: "user", content: "What's the plan?" }]);
  expect(second.done.repeat).toBeUndefined();
  expect(second.done.text).toStartWith("White can expand");
});

test("repeats() catches restated answers but not new ones", async () => {
  const { repeats } = await import("../../server/insights/luna");
  expect(repeats(GOOD, GOOD)).toBe(true);
  expect(repeats(GOOD, GOOD.replace("calmly", "quietly"))).toBe(true);
  expect(repeats(GOOD, "Na3 puts the knight on the rim, so a3 is calmer.")).toBe(false);
});

test("the panel sends each question once, after the answers it follows", async () => {
  const { lunaHistory } = await import("../../web/components/LunaPanel");
  const msg = (role: "user" | "assistant" | "note", text: string) => ({ role, text, moveRefs: [] });
  expect(lunaHistory([], "why?")).toEqual([{ role: "user", content: "why?" }]);
  // A question answered only by a note is dropped, so turns still alternate.
  expect(lunaHistory([msg("user", "plan?"), msg("assistant", "A"), msg("user", "again?"), msg("note", "nothing new")], "what if Nf6?"))
    .toEqual([{ role: "user", content: "plan?" }, { role: "assistant", content: "A" }, { role: "user", content: "what if Nf6?" }]);
});
