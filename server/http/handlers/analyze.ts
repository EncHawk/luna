import { evidenceFor } from "./evidence";
import { analyzeRequestSchema } from "../../../shared/schemas";
import { AppError } from "../../../shared/errors";
import { Position } from "../../chess/position";
import type { Analyzer } from "../../engine/analyze";
import { readJson } from "../middleware";
import { sse } from "../sse";

export async function analyze(req: Request, analyzer: Analyzer) {
  const { fen, facts, probes, ...opts } = await readJson(req, analyzeRequestSchema);
  if ((facts || probes) && opts.movetime !== undefined) throw new AppError("bad_request", "Evidence requires a deterministic depth search");
  const result = await analyzer.analyze(fen, { ...opts, ...(facts || probes ? { exact: true } : {}), signal: req.signal });
  if (facts || probes) result.evidence = await evidenceFor({ fen, ...(opts.depth === undefined ? {} : { depth: opts.depth }), ...(opts.multipv === undefined ? {} : { multipv: opts.multipv }) }, analyzer, req.signal, !!probes, result);
  return Response.json(result);
}
export function analysisStream(req: Request, analyzer: Analyzer) {
  const params = new URL(req.url).searchParams;
  const input: Record<string, unknown> = Object.fromEntries(params);
  for (const field of ["depth", "multipv"]) if (params.has(field)) input[field] = Number(params.get(field));
  // The GET contract intentionally has only these three query fields.
  if ([...params.keys()].some(key => !["fen", "depth", "multipv"].includes(key))) throw new AppError("bad_request", "Unknown analysis query field");
  const parsed = analyzeRequestSchema.safeParse(input);
  if (!parsed.success) throw new AppError("bad_request", "Request validation failed", { fields: parsed.error.flatten() });
  const { fen, ...opts } = parsed.data;
  const canonical = Position.fromStrictFen(fen).fen();
  return sse(req, async (signal, send) => {
    for await (const update of analyzer.analyzeStream(canonical, { ...opts, live: true, signal })) {
      send("fen" in update ? "done" : "progress", update);
    }
  });
}
