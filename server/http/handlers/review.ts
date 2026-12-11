import type { Level } from "../../../shared/types";
import type { Narrator } from "../../narrator/explain";
import { buildEvidencePacket } from "../../facts";
import { Position } from "../../chess/position";
import { narrate } from "./explain";
import type { Database } from "bun:sqlite";
import { AppError } from "../../../shared/errors";
import { reviewExplainRequestSchema, reviewRequestSchema } from "../../../shared/schemas";
import { parsePgnText, dedupeKey } from "../../chess/pgn";
import { gamesRepository } from "../../db/repos/games";
import type { ReviewJobs } from "../../review/job";
import { readJson } from "../middleware";
import { sse } from "../sse";
import { requireDatabase } from "./imports";
export function requireJobs(jobs?: ReviewJobs | null): ReviewJobs {
  if (!jobs) throw new AppError("internal", "Review storage unavailable"); return jobs;
}
export async function startReview(req: Request, db: Database | null, jobs?: ReviewJobs | null, reviewDepth = 16) {
  const runner = requireJobs(jobs), repository = gamesRepository(requireDatabase(db)), input = await readJson(req, reviewRequestSchema.safeExtend({ depth: reviewRequestSchema.shape.depth.removeDefault().default(reviewDepth) }));
  let game;
  if (input.pgn) {
    const parsed = parsePgnText(input.pgn);
    if (parsed.length !== 1) throw new AppError("bad_request", "Review requires exactly one game");
    game = repository.save(parsed[0]!, "pgn", dedupeKey(parsed[0]!), input.side);
  } else game = repository.get(input.gameId!);
  return Response.json({ reviewId: runner.start(game, input).id }, { status: 202 });
}
export function reviewEvents(req: Request, id: string, jobs?: ReviewJobs | null) {
  const runner = requireJobs(jobs); runner.storage.get(id);
  return sse(req, async (signal, send) => { for await (const item of runner.events(id, signal)) send(item.event, item.data); });
}

export async function explainReview(req: Request, id: string, jobs?: ReviewJobs | null, narrator?: Narrator, defaultLevel: Level = "intermediate") {
  const review = requireJobs(jobs).storage.get(id);
  const input = await readJson(req, reviewExplainRequestSchema.extend({ level: reviewExplainRequestSchema.shape.level.default(defaultLevel) }));
  const ply = review.plies.find(p => p.ply === input.ply);
  if (!ply) throw new AppError("not_found", "This ply has no stored review analysis");
  if (!narrator) throw new AppError("internal", "Narrator unavailable");
  const previous = review.plies.find(p => p.ply === ply.ply - 1);
  const type = ["best", "only_move", "good"].includes(ply.classification) ? "why_good" : "why_mistake";
  return narrate(req, narrator, { fen: ply.fenBefore, move: ply.uci, type, level: input.level }, async signal => {
    signal.throwIfAborted();
    // Reuse authoritative review scores; imported headers and text never enter the packet.
    const evidence = ply.analysis.evidence;
    const probes = evidence?.playedMove?.move.uci === ply.uci ? evidence.threats : undefined;
    const packet = buildEvidencePacket(Position.fromStrictFen(ply.fenBefore), ply.analysis, ply.uci, probes, undefined, ply.afterAnalysis);
    if (previous && Position.fromStrictFen(previous.fenBefore).play(previous.uci).fen() === ply.fenBefore) packet.lastMove = { fenBefore: previous.fenBefore, move: previous.move };
    return packet;
  });
}
