import { AppError } from "../../../shared/errors";
import { evidenceRequestSchema } from "../../../shared/schemas";
import type { AnalysisResult, EvidenceRequest, Probes } from "../../../shared/types";
import { Position } from "../../chess/position";
import type { Analyzer } from "../../engine/analyze";
import { nullMoveProbe } from "../../engine/probes";
import { buildEvidencePacket } from "../../facts";
import { readJson } from "../middleware";

export async function evidenceFor(input: EvidenceRequest, analyzer: Analyzer, signal: AbortSignal, probes = true, analysis?: AnalysisResult) {
  const position = Position.fromStrictFen(input.fen);
  // Validate a played move before spending engine time.
  const after = input.move ? position.play(input.move) : undefined;
  if (analyzer.pool.engines.some(e => e.options.threads !== 1)) throw new AppError("bad_request", "Deterministic evidence requires ENGINE_THREADS=1");
  const opts = { ...(input.depth === undefined ? {} : { depth: input.depth }), ...(input.multipv === undefined ? {} : { multipv: input.multipv }), signal, exact: true };
  const root = analysis ?? await analyzer.analyze(position.fen(), opts);
  const afterAnalysis = after ? await analyzer.analyze(after.fen(), opts) : undefined;
  let threats: Probes | undefined;
  if (probes) threats = {
    threatBefore: await nullMoveProbe(position.fen(), "before", { analyzer, analysis: root, signal }),
    threatAfter: await nullMoveProbe(position.fen(), "after", { analyzer, ...(input.move ? { move: input.move } : {}), ...(afterAnalysis ? { analysis: afterAnalysis } : {}), signal }),
  };
  return buildEvidencePacket(position, root, input.move, threats, undefined, afterAnalysis);
}
export async function evidence(req: Request, analyzer: Analyzer) {
  return Response.json(await evidenceFor(await readJson(req, evidenceRequestSchema), analyzer, req.signal));
}
