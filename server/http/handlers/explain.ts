import { AppError } from "../../../shared/errors";
import { explainRequestSchema } from "../../../shared/schemas";
import type { ExplainRequest } from "../../../shared/types";
import { Position } from "../../chess/position";
import type { Analyzer } from "../../engine/analyze";
import type { Narrator } from "../../narrator/explain";
import { readJson } from "../middleware";
import { sse } from "../sse";
import { evidenceFor } from "./evidence";

export async function explain(req: Request, analyzer: Analyzer, narrator: Narrator) {
  const input = await readJson(req, explainRequestSchema) as ExplainRequest;
  const position = Position.fromStrictFen(input.fen);
  if (input.move) position.play(input.move);
  for (const move of input.moves ?? []) position.play(move);
  if (input.type === "human_vs_engine") throw new AppError("bad_request", "Human comparison requires Maia evidence (M7)");
  return sse(req, async (signal, send) => {
    const packet = await evidenceFor({ fen: position.fen(), ...(input.move ? { move: input.move } : {}), ...(input.depth ? { depth: input.depth } : {}), multipv: input.type === "compare" ? 5 : input.multipv ?? 3 }, analyzer, signal);
    if (input.type === "compare" && input.moves?.some(m => !packet.lines.some(l => l.move.uci === m))) throw new AppError("bad_request", "Both comparison moves must have engine evidence in the top five lines");
    for await (const item of narrator.explain(packet, input, signal)) send(item.event, item.data);
  });
}
