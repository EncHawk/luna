import type { Maia } from "../../engine/maia";
import { AppError } from "../../../shared/errors";
import { z } from "zod";
import { explainRequestSchema } from "../../../shared/schemas";
import type { EvidencePacket, ExplainRequest, Level } from "../../../shared/types";
import { Position } from "../../chess/position";
import type { Analyzer } from "../../engine/analyze";
import type { Narrator } from "../../narrator/explain";
import { readJson } from "../middleware";
import { sse } from "../sse";
import { evidenceFor } from "./evidence";
const activeClients = new WeakMap<Narrator, Map<string, AbortController>>();

export function cancelNarrations(narrator: Narrator) {
  for (const controller of activeClients.get(narrator)?.values() ?? []) controller.abort(new AppError("aborted", "Narrator settings changed"));
}

export async function explain(req: Request, analyzer: Analyzer, narrator: Narrator, maia?: Maia, defaults?: { depth: number; multipv: number; humanRating?: number; defaultLevel?: Level }) {
  const input = await readJson(req, z.preprocess(value => value && typeof value === "object" && !Array.isArray(value) ? { level: defaults?.defaultLevel ?? "intermediate", ...value } : value, explainRequestSchema)) as ExplainRequest;
  const position = Position.fromStrictFen(input.fen);
  if (input.move) position.play(input.move);
  for (const move of input.moves ?? []) position.play(move);
  if (input.type === "human_vs_engine" && !maia?.health.available) throw new AppError("engine_unavailable", "Human comparison requires configured lc0 and Maia weights");
  const depth = input.depth ?? defaults?.depth, multipv = input.multipv ?? defaults?.multipv;
  return narrate(req, narrator, input, async signal => {
    const human = input.type === "human_vs_engine" ? await maia!.humanMoves(position.fen(), input.rating ?? defaults?.humanRating ?? 1500, signal,
      { ...(depth === undefined ? {} : { depth }), ...(multipv === undefined ? {} : { multipv }) }) : undefined;
    const played = human?.moves[0]?.uci ?? input.move;
    const packet = await evidenceFor({ fen: input.fen, ...(input.lastMove ? { lastMove: input.lastMove } : {}), ...(played ? { move: played } : {}), ...(depth === undefined ? {} : { depth }), multipv: input.type === "compare" ? 5 : multipv ?? 3 }, analyzer, signal);
    if (input.type === "compare" && input.moves?.some(m => !packet.lines.some(l => l.move.uci === m))) throw new AppError("bad_request", "Both comparison moves must have engine evidence in the top five lines");
    return human ? { ...packet, humanlike: human } : packet;
  });
}

// Both position and stored-review explanations share client supersession and verified output.
export function narrate(req: Request, narrator: Narrator, input: ExplainRequest, evidence: (signal: AbortSignal) => Promise<EvidencePacket>) {
  const client = req.headers.get("x-narration-client") ?? "local";
  if (!/^[A-Za-z0-9_-]{1,80}$/.test(client)) throw new AppError("bad_request", "Invalid narration client id");
  let clients = activeClients.get(narrator);
  if (!clients) { clients = new Map(); activeClients.set(narrator, clients); }
  if (!clients.has(client) && clients.size >= 128) throw new AppError("bad_request", "Too many active narration clients");
  clients.get(client)?.abort(new AppError("aborted", "Explanation superseded by this client"));
  const controller = new AbortController(); clients.set(client, controller);
  return sse(req, async (requestSignal, send) => {
    const signal = AbortSignal.any([requestSignal, controller.signal]);
    try {
      const packet = await evidence(signal);
      for await (const item of narrator.explain(packet, input, signal)) send(item.event, item.data);
    } finally { if (clients.get(client) === controller) clients.delete(client); }
  });
}
