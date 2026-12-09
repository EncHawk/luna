import type { AnalysisResult, ProbeResult } from "../../shared/types";
import { forSide } from "../../shared/winprob";
import { Position } from "../chess/position";
import type { Analyzer } from "./analyze";

export async function nullMoveProbe(fen: string, kind: "before" | "after", options: {
  analyzer: Analyzer; move?: string; analysis?: AnalysisResult; signal?: AbortSignal;
}): Promise<ProbeResult> {
  let position = Position.fromStrictFen(fen);
  const skip = (reason: NonNullable<ProbeResult["skipped"]>): ProbeResult => ({ kind, skipped: reason, real: false });
  if (kind === "after") {
    if (!options.move) return skip("no_move");
    position = position.play(options.move);
  }
  if (position.status().check) return skip(kind === "before" ? "in_check" : "move_gives_check");
  if (position.status().stalemate) return skip("terminal");
  const fields = position.fen().split(" ");
  fields[1] = position.turn === "w" ? "b" : "w"; fields[3] = "-";
  let flipped: Position;
  try { flipped = Position.fromStrictFen(fields.join(" ")); }
  catch { return skip("illegal_flip"); }
  const opts = { depth: 14, multipv: 1, priority: 2 as const, exact: true, ...(options.signal ? { signal: options.signal } : {}) };
  const baseline = options.analysis?.fen === position.fen() ? options.analysis : await options.analyzer.analyze(position.fen(), opts);
  const probe = await options.analyzer.analyze(flipped.fen(), opts);
  const line = probe.lines[0];
  if (!line || !baseline.score || !probe.score) return skip("terminal");
  const swingPct = forSide(baseline.score, position.turn).winPct - forSide(probe.score, position.turn).winPct;
  return { kind, fen: flipped.fen(), threatMove: line.move, pvUci: line.pvUci.slice(0, 8), pvSan: line.pvSan.slice(0, 8), swingPct,
    real: swingPct >= 10 || line.move.flags.includes("capture") || line.move.flags.includes("mate") };
}
