/**
 * Writes android/parity/luna.json: what the desktop's Luna code (server/insights) produces for packets that are
 * already in android/parity, so the Kotlin port in :coach can be compared with it.
 *   bun android/tools/luna-parity-export.ts
 */
import { readdirSync, readFileSync, writeFileSync } from "node:fs";
import { join } from "node:path";
import type { ChatMessage, GenerationOptions } from "../../server/narrator/client";
import { LunaInsights, checkReply, repeats } from "../../server/insights/luna";
import { featuresFromPacket } from "../../server/insights/features";
import { questionMoves } from "../../server/insights/questions";
import { dropRatingTalk } from "../../server/insights/rating";
import { playRequest, renderChatPrompt } from "../../server/insights/tools";

const parity = join(import.meta.dir, "../parity");
const load = (name: string) => JSON.parse(readFileSync(join(parity, name), "utf8"));
const names = (dir: string) => readdirSync(join(parity, dir)).filter(f => f.endsWith(".json")).sort().map(f => `${dir}/${f}`);
const files = [...names("evidence"), ...names("narration").filter((_, i) => i % 4 === 0)];
const HUMAN = (packet: any) => ({ rating: 1500, moves: packet.lines.map((l: any, i: number) => ({ uci: l.move.uci, san: l.move.san, prob: [44.44, 21.25, 2.9][i] ?? 1 })), flags: ["hard_to_find"] }) as any;

function texts(packet: any): string[] {
  const [a, b] = packet.lines, best = a.move.san, second = b?.move.san ?? best, pv = a.pvSan;
  const piece = packet.position.pieces.w[0] ?? "K on e1";
  const long = `${best} is the move here, because it keeps every piece working together and leaves the king safe. After ${pv.join(" and then ")} the plan is simple. ${second} is also playable, but it gives the other side more time, so start with ${best} and only then look for an attack on the weak squares around the king.`;
  return [long, long.replace(best, `**${best}**`), `${best} wins. White is winning.`, `Black is clearly better after ${second}. White is in trouble.`, "The position is roughly equal, and Nf3 or O-O is natural.",
    `Most players choose ${second}, but ${best} is hard to find.`, `1. ${best} is best by +1.5, says Stockfish at depth 18 with 60%.`, `It is mate. The knight on f3 and the e4 pawn hold. The ${piece.toLowerCase()} stays.`,
    `If you play ${second} instead of ${best}, it allows ${pv[1] ?? "nothing"}. The pawn on ${a.move.to} and the square ${a.move.from} matter.`, `Try ${best}. ${pv[1] ?? best} is the reply, and ${pv[2] ?? best} continues. a4, a5 and e5 are pawn moves.`, "", "- a list item"];
}

const cases = files.map(file => {
  const fixture = load(file), packet = structuredClone(fixture.expected.packet);
  // A last move, as the evidence handler adds it, on every third case that has a played move.
  const service = new LunaInsights({} as any);
  const human = packet.lines.length && file.length % 2 ? HUMAN(packet) : null;
  if (!packet.lines.length || !packet.eval) return { file, terminal: true };
  const brief = service.brief("k", packet, human, 1500), f = featuresFromPacket(packet, human, 1500);
  return {
    file, human, messages: brief.messages, chat: (m => Array.isArray(m) ? m : [m])(renderChatPrompt(f)),
    texts: texts(packet).map(text => ({ text, insight: checkReply(text, f, "insight"), reply: checkReply(text, f, "reply"), refs: service.moveRefs(text, brief) })),
    play: [[packet.lines[0].move.san], packet.lines[0].pvSan, [packet.lines[0].move.san.replace("x", ""), "Nxe4"], ["e5"], ["O-O"], ["Qh9"], []].map(moves => ({ moves, result: playRequest(f.fen, moves) })),
  };
});

/** Runs scripted conversations over the start position; the script stands in for the model. */
const start = load("evidence/01-start.json").expected.packet;
const after = Object.fromEntries(files.map(f => load(f)).filter(f => f.expected.packet.lines.length).map(f => [f.expected.packet.position.fen, f.expected.packet]));
interface Reply { content: string; toolCalls?: { name: string; arguments: Record<string, unknown> }[] }
async function talk(name: string, history: any[], replies: Reply[]) {
  const sent: { messages: ChatMessage[]; temperature: number; tools: boolean }[] = [], script = [...replies];
  const next = (messages: any[], options: GenerationOptions, tools: boolean) => { sent.push({ messages: structuredClone(messages), temperature: options.temperature, tools }); return script.shift() ?? { content: "" }; };
  const runtime: any = { state: "ready", modelFile: "Luna", modelHash: "x", async ensureReady() {}, async *generate(m: any, o: any) { yield next(m, o, false).content; },
    async chat(m: any, o: any) { const r = next(m, o, !!o.tools?.length); return { content: r.content, toolCalls: r.toolCalls ?? [] }; } };
  const service = new LunaInsights(runtime), brief = service.brief("k", start, null, 1500), events: any[] = [];
  const briefAt = async (fen: string) => { const p = structuredClone(after[fen] ?? { ...start, position: { ...start.position, fen } }); return service.brief(fen, p, null, 1500); };
  for await (const e of service.talk(brief, history, new AbortController().signal, { briefAt })) if (e.event !== "token" && e.event !== "status") events.push(e);
  return { name, history, replies, events, sent };
}
const GOOD = "The position is roughly equal, and White can start calmly. a3 is a quiet first move that keeps every option open, and Black answers with a5. a4 is a similar idea, while Na3 develops the knight to the rim. None of these moves changes the balance, so White can choose freely and play for a slow game.";
const ask = (content: string) => [{ role: "assistant", content: GOOD }, { role: "user", content }];
const talks = [
  await talk("insight", [], [{ content: GOOD }]),
  await talk("insight-retry", [], [{ content: "Stockfish says Nf3 wins at once." }, { content: GOOD }]),
  await talk("insight-bad", [], [{ content: "Nf3 wins." }, { content: "Nf3 wins at this rating." }]),
  await talk("named-moves", ask("Why not Na3?"), [{ content: "Na3 puts the knight on the rim, so a3 is calmer." }]),
  await talk("illegal", ask("What about Nxe4?"), [{ content: "Nxe4 cannot be played, because White has no knight that reaches e4." }]),
  await talk("model-tool", ask("What is the plan?"), [{ content: "", toolCalls: [{ name: "analyse", arguments: { moves: ["a3", "a5"] } }] }, { content: "After a3 and a5, White plays a4 or Na3 and keeps things quiet." }]),
  await talk("unknown-tool", ask("What is the plan?"), [{ content: "", toolCalls: [{ name: "search", arguments: {} }] }, { content: "White keeps things quiet with a3." }]),
  await talk("repeat", ask("And now?"), [{ content: GOOD }, { content: GOOD }]),
  await talk("empty", ask("And now?"), [{ content: "" }, { content: "a4 gains space on the wing." }]),
  await talk("unverified", ask("And now?"), [{ content: "Qh5 mates and Nf3 helps." }, { content: "Qh5 is strong." }, { content: "a3 is calm." }]),
];
const rating = ["Hard to find at this rating.", "At your level, dxc3 is common.", "For a 1500 player, Nf3 is natural. Around 1500, people play e4.", "Players rated about 1500 often miss it , and lose.", "At this rating, the idea is simple.", "Nothing here."];
const questions = ["after Bc4 isnt there Nxe4 for black ??", "why is the pawn on d4 weak?", "what about bc4?", "e4 or d4?", "O-O-O then Qxf7#!", "Is exd8=Q+ legal, or e8=Q?", "from e2 to e4", "Nbd7 R1e2"];
writeFileSync(join(parity, "luna.json"), JSON.stringify({ note: "server/insights over packets in this folder; see tools/luna-parity-export.ts", cases, talks,
  rating: rating.map(text => ({ text, result: dropRatingTalk(text) })), questions: questions.map(text => ({ text, moves: questionMoves(text) })),
  repeats: [["a b c d e", "a b c d e f"], ["one two", "three four"], ["x", ""]].map(([a, b]) => ({ a, b, result: repeats(a!, b!) })) }) + "\n");
console.log(`${cases.length} packets, ${talks.length} conversations`);
