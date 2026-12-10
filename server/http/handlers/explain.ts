import { AppError } from "../../../shared/errors";
import { explainRequestSchema } from "../../../shared/schemas";
import type { EvidencePacket, ExplainRequest } from "../../../shared/types";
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

export async function explain(req: Request, analyzer: Analyzer, narrator: Narrator, defaults?: { depth: number; multipv: number }) {
  const input = await readJson(req, explainRequestSchema) as ExplainRequest;
  const position = Position.fromStrictFen(input.fen);
  if (input.move) position.play(input.move);
  for (const move of input.moves ?? []) position.play(move);
  if (input.type === "human_vs_engine") throw new AppError("bad_request", "Human comparison requires Maia evidence (M7)");
  return narrate(req, narrator, input, async signal => {
    const packet = await evidenceFor({ fen: position.fen(), ...(input.move ? { move: input.move } : {}), ...(input.depth ?? defaults?.depth ? { depth: input.depth ?? defaults?.depth } : {}), multipv: input.type === "compare" ? 5 : input.multipv ?? defaults?.multipv ?? 3 }, analyzer, signal);
    if (input.type === "compare" && input.moves?.some(m => !packet.lines.some(l => l.move.uci === m))) throw new AppError("bad_request", "Both comparison moves must have engine evidence in the top five lines");
    return packet;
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
