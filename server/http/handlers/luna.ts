import { AppError } from "../../../shared/errors";
import { MAIA_RATINGS } from "../../../shared/constants";
import { lunaRequestSchema } from "../../../shared/luna";
import type { Analyzer } from "../../engine/analyze";
import type { Maia } from "../../engine/maia";
import type { LunaInsights } from "../../insights/luna";
import { questionLine } from "../../insights/questions";
import { readJson } from "../middleware";
import { sse } from "../sse";
import { evidenceFor } from "./evidence";

// Luna was trained on depth-18 (DEFAULT_DEPTH), MultiPV 3 briefs with 8-ply lines; the live brief must match,
// so it ignores the analysis board's own depth and MultiPV settings.
const MULTIPV = 3;
const clients = new Map<string, AbortController>();

export async function luna(req: Request, analyzer: Analyzer, insights: LunaInsights, maia: Maia | undefined, defaults: { depth: number; humanRating: number }) {
  const input = lunaRequestSchema.parse(await readJson(req, lunaRequestSchema));
  const client = req.headers.get("x-luna-client") ?? "local";
  if (!/^[A-Za-z0-9_-]{1,80}$/.test(client)) throw new AppError("bad_request", "Invalid Luna client id");
  if (!clients.has(client) && clients.size >= 128) throw new AppError("bad_request", "Too many active Luna clients");
  // One conversation per tab: a new question or position supersedes the previous answer.
  clients.get(client)?.abort(new AppError("aborted", "Superseded by a newer question"));
  const controller = new AbortController(); clients.set(client, controller);
  const rating = input.rating ?? defaults.humanRating, depth = input.depth ?? defaults.depth;
  const briefFor = async (fen: string, lastMove: { fenBefore: string; uci: string } | undefined, signal: AbortSignal, send: (event: string, data: unknown) => void) => {
    const key = [fen, lastMove?.fenBefore ?? "", lastMove?.uci ?? "", rating, depth].join("|");
    const cached = insights.cachedBrief(key);
    if (cached) return cached;
    send("status", { state: "evidence", message: "Reading the position…" });
    const packet = await evidenceFor({ fen, ...(lastMove ? { lastMove } : {}), depth, multipv: MULTIPV }, analyzer, signal);
    if (!packet.lines.length) throw new AppError("bad_request", "The game is over in that position, so there is nothing left to explain");
    // Human-move data exists only up to Maia's 1900 ceiling; without lc0 Luna speaks from the engine alone.
    const human = maia?.health.available && (MAIA_RATINGS as readonly number[]).includes(rating)
      ? await maia.humanMoves(fen, rating, signal, { depth, multipv: MULTIPV }).catch(error => { signal.throwIfAborted(); void error; return null; })
      : null;
    return insights.brief(key, packet, human, rating);
  };
  return sse(req, async (requestSignal, send) => {
    const signal = AbortSignal.any([requestSignal, controller.signal]);
    try {
      const question = input.history.at(-1)?.role === "user" ? input.history.at(-1)!.content : undefined;
      const line = question ? questionLine(input.fen, question) : null;
      if (line) {
        // Luna explains positions; it does not calculate. A question that names moves gets fresh
        // engine evidence for the position those moves reach, and Luna explains that position.
        const last = line.played.at(-1)!;
        send("focus", { label: line.label, fen: line.fen, skipped: line.skipped });
        const brief = await briefFor(line.fen, { fenBefore: last.fenBefore, uci: last.uci }, signal, send);
        for await (const item of insights.talk(brief, [], signal)) send(item.event, item.data);
      } else {
        // The model only sees the conversation from Luna's first answer on. A first question with no answer
        // before it gets Luna's insight, which is what it would repeat anyway.
        const first = input.history.findIndex(t => t.role === "assistant");
        const brief = await briefFor(input.fen, input.lastMove, signal, send);
        for await (const item of insights.talk(brief, first < 0 ? [] : input.history.slice(first), signal)) send(item.event, item.data);
      }
    } finally { if (clients.get(client) === controller) clients.delete(client); }
  });
}
