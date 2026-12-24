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

test("the analyse tool plays named moves, explains illegal ones from the board, and pairs its lines", async () => {
  const { questionMoves } = await import("../../server/insights/questions");
  const { playRequest, illegalReason, analysisResult } = await import("../../server/insights/tools");
  const { Position } = await import("../../server/chess/position");
  const sicilian = "rnbqkbnr/pp2pppp/3p4/8/3pP3/5N2/PPP2PPP/RNBQKB1R w KQkq - 0 4";
  expect(questionMoves("after Bc4 isnt there Nxe4 for black ??")).toEqual(["Bc4", "Nxe4"]);
  expect(questionMoves("why is the pawn on d4 weak?")).toEqual([]);
  expect(questionMoves("what about bc4?")).toEqual([]);
  const asked = playRequest(sicilian, ["Bc4", "Nxe4"]);
  expect(asked.played.map(m => m.san)).toEqual(["Bc4"]);
  expect(asked.notLegal).toEqual({ move: "Nxe4", reason: "Black has no knight that can move to e4 in this position." });
  // Lenient SAN: a missing capture sign still finds the move; the other side's move is named as such.
  expect(playRequest(sicilian, ["Nd4"]).played.map(m => m.san)).toEqual(["Nxd4"]);
  expect(illegalReason(Position.fromStrictFen(sicilian), "e5")).toBe("It is White's move, and e5 is a Black move.");
  // The engine layer, not Luna, decides whose move it is: one `turn`, Lichess numbers from the real move counter.
  const result = analysisResult(sicilian, ["Bc4"], { fen: asked.fen, eval: { cp: 13, mate: null, winPct: 51 }, lines: [{ pvSan: ["Nf6", "Nxd4", "e6", "Bd3"], cp: 13, mate: null, winPct: 51 }] });
  expect(result.turn).toBe("black");
  expect(result.played).toBe("4. Bc4");
  expect(result.lines[0]!.moves).toBe("4... Nf6 5. Nxd4 e6 6. Bd3");
  expect(Object.keys(result)[0]).toBe("turn");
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

test("prompts load from prompts/ by pinned version; the trained prompt never changes", async () => {
  const { createHash } = await import("node:crypto");
  const { prompt, parsePrompt, PROMPT_VERSIONS } = await import("../../server/insights/prompts");
  // prompts/insights/v1.md is what Luna was fine-tuned on: this hash must never move.
  expect(createHash("sha256").update(INSIGHTS_SYSTEM).digest("hex").slice(0, 16)).toBe("8a62a8b67959e206");
  for (const name of Object.keys(PROMPT_VERSIONS) as (keyof typeof PROMPT_VERSIONS)[]) expect(() => prompt(name, { move_rule: "x", brief: "y" })).not.toThrow();
  expect(() => prompt("coach-chat", { move_rule: "x" })).toThrow("needs {{brief}}");
  const parsed = parsePrompt("---\nname: t\nversion: v1\nvars: a\n---\nOne\nline.\n\nTwo {{a}}.\n");
  expect(parsed.body).toBe("One line.\nTwo {{a}}.");
});

/** A tool-calling Luna: each chat turn is scripted, every request recorded. */
class FakeToolLuna extends FakeLuna {
  chats: { messages: unknown[]; tools: boolean }[] = [];
  constructor(private turns: { content: string; toolCalls: { name: string; arguments: Record<string, unknown> }[] }[]) { super([]); }
  async chat(messages: unknown[], options: { tools?: unknown[] }) {
    this.chats.push({ messages: structuredClone(messages), tools: !!options.tools?.length });
    return this.turns.shift() ?? { content: "", toolCalls: [] };
  }
}

test("follow-ups run in the chat prompt: named moves are analysed first, Luna can ask for more, answers are checked against every line it saw", async () => {
  const fake = new FakeToolLuna([
    { content: "", toolCalls: [{ name: "analyse", arguments: { moves: ["Na3"] } }] },
    { content: "a4 gains space on the queenside, and Black answers a5. Na3 is the other idea, and after Na3 Black plays a5 as well, so neither move changes the balance.", toolCalls: [] },
  ]);
  const luna = new LunaInsights(fake), brief = luna.brief("k", start, null, 1900), events: LunaEvent[] = [], asked: string[] = [];
  // Each reached position (after a4, after Na3) gets its own Black-to-move line: ..a5, Nf3.
  const tools = { briefAt: async (fen: string) => { asked.push(fen); return { ...brief, features: { ...brief.features, fen, turn: "b" as const, lines: [{ ...brief.features.lines[0]!, san: "a5", uci: "a7a5", pvSan: ["a5", "Nf3"], pvUci: ["a7a5", "g1f3"] }] } }; } };
  for await (const e of luna.talk(brief, [{ role: "assistant", content: GOOD }, { role: "user", content: "What about a4?" }], new AbortController().signal, tools)) events.push(e);
  expect(events.filter(e => e.event === "tool").map(e => (e.data as { label: string }).label)).toEqual(["1. a4", "1. Na3"]);
  expect(asked.map(f => f.split(" ")[1])).toEqual(["b", "b"]);
  const first = fake.chats[0]!.messages as { role: string; content: string; tool_calls?: unknown }[];
  expect(first[0]!.content).toContain("Notes on the current position:");
  expect(first[0]!.content).toContain("Main line: 1. a3 a5 2. Ra2");
  expect(first.map(m => m.role)).toEqual(["system", "assistant", "user", "assistant", "tool"]);
  const seeded = JSON.parse(first.at(-1)!.content);
  expect(seeded.played).toBe("1. a4");
  expect(seeded.turn).toBe("black");
  expect(seeded.lines[0].moves).toBe("1... a5 2. Nf3");
  expect(first[0]!.content).toContain("Lichess");
  expect(fake.chats[0]!.tools).toBe(true);
  const done = events.find(e => e.event === "done")!.data as Extract<LunaEvent, { event: "done" }>["data"];
  expect(done.kind).toBe("reply");
  expect(done.check).toEqual({ ok: true, reasons: [] });
  expect(done.moveRefs.map(r => r.san)).toContain("Na3");
});

test("rating talk is removed from Luna's answers, moves and casing intact", async () => {
  const { dropRatingTalk } = await import("../../server/insights/rating");
  expect(dropRatingTalk("Rxe6 is the only good move, and it is hard to find at this rating.")).toBe("Rxe6 is the only good move, and it is hard to find.");
  expect(dropRatingTalk("dxc3 is the move almost everyone at this level plays, and it is correct.")).toBe("dxc3 is the move almost everyone plays, and it is correct.");
  expect(dropRatingTalk("At this rating, most players choose Nc6, but Nf6 is better.")).toBe("Most players choose Nc6, but Nf6 is better.");
  expect(dropRatingTalk("At this level, dxc3 is what most players play.")).toBe("dxc3 is what most players play.");
  expect(dropRatingTalk("A 1500-rated player would usually play e5 here.")).toBe("A player would usually play e5 here.");
  expect(dropRatingTalk("Qh3+ is the only good move because it checks the king on g2.")).toBe("Qh3+ is the only good move because it checks the king on g2.");
  // End to end: the insight Luna streams is cleaned before the check and the hover links.
  const { done } = await run(new LunaInsights(new FakeLuna([`${GOOD} Na3 is hard to find at this rating.`])));
  expect(done.text).not.toMatch(/rating|level/i);
  expect(done.moveRefs.every(r => done.text.slice(r.start, r.end) === r.san)).toBe(true);
});

test("a reply that names a move no line backs is tried once more, and the cleaner answer is shown", async () => {
  const bad = "a4 is fine, but the better idea is Nxh5, winning a piece.", good = "a4 gains space, and Black answers a5.";
  const ask = async (replies: string[]) => {
    const fake = new FakeToolLuna(replies.map(content => ({ content, toolCalls: [] })));
    const luna = new LunaInsights(fake), brief = luna.brief("k", start, null, 1900), events: LunaEvent[] = [];
    const tools = { briefAt: async () => brief };
    for await (const e of luna.talk(brief, [{ role: "user", content: "White played a4 here. Is it a good move?" }], new AbortController().signal, tools)) events.push(e);
    return { fake, events, done: events.find(e => e.event === "done")!.data as Extract<LunaEvent, { event: "done" }>["data"], shown: events.filter(e => e.event === "token").map(e => (e.data as { text: string }).text).join("") };
  };
  const fixed = await ask([bad, good]);
  expect(fixed.done.text).toBe(good); expect(fixed.done.check.ok).toBe(true); expect(fixed.shown).toBe(good);
  expect(fixed.events.filter(e => e.event === "retry")).toHaveLength(1);
  // Later bad answers are never preferred, and the warning stays on the first.
  const still = await ask([bad, `${bad} Then Qxh7 mates.`, bad]);
  expect(still.done.text).toBe(bad); expect(still.done.check.ok).toBe(false); expect(still.fake.chats).toHaveLength(3);
  expect((await ask([good])).fake.chats).toHaveLength(1);
});

test("move questions name only the played move, so the engine analyses that move and not a made-up line", async () => {
  const { moveTopic, humanTopic } = await import("../../web/components/lunaTopics");
  const { questionMoves } = await import("../../server/insights/questions");
  for (const verdict of ["best", "only_move", "good", "inaccuracy", "mistake", "blunder", null] as const) for (const san of ["Nf6", "f4", "O-O", "exd5", "e8=Q+", "Qxf7#"]) {
    const topic = moveTopic({ san, by: "w", verdict });
    expect(topic.label).toBe(`Explain ${san}`);
    expect(questionMoves(topic.question)).toEqual([san.replace(/[+#]$/, "")]);
  }
  expect(moveTopic({ san: "Nf6", by: "b", verdict: "blunder" }).question).toBe("Black played Nf6 here, and it was marked a blunder. Why is it wrong, and what should Black have played instead?");
  for (const best of [true, false]) expect(questionMoves(humanTopic("e5", best).question)).toEqual(["e5"]);
});
