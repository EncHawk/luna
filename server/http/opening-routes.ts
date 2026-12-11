import { readFileSync, statSync } from "node:fs";
import { z } from "zod";
import type { Database } from "bun:sqlite";
import type { OpeningLine, PrepResult, PrepSection } from "../../shared/openings";
import type { AnalysisResult, Score, Settings } from "../../shared/types";
import { START_FEN } from "../../shared/constants";
import { AppError } from "../../shared/errors";
import { Position } from "../chess/position";
import { naturalCandidate } from "../chess/prep-mistake";
import { parseOpeningLines } from "../chess/openings";
import { prepRepository } from "../db/repos/opening-prep";
import type { Analyzer } from "../engine/analyze";
import { PrepAnalysis, prefetchLine } from "../engine/prep";
import { buildEvidencePacket } from "../facts";
import { verificationContext } from "../facts/narration";
import { prepAlternative, prepWalkthrough } from "../narrator/prep";
import { readJson } from "./middleware";
import { openingsPath } from "./handlers/pgn-tree";
import { sse } from "./sse";

const inputSchema = z.object({ id: z.string().max(16), ply: z.number().int().min(0).max(256) }).strict();
export function openingRoutes(db: Database | null, dbPath: string, analyzer: Analyzer,
  route: (method: string, handler: (req: Request) => Response | Promise<Response>) => (req: Request) => Promise<Response>, settings: () => Settings, existing?: PrepAnalysis | null) {
  const prep = existing ?? (db ? new PrepAnalysis(analyzer, prepRepository(db)) : null);
  let catalog: { path: string; mtime: number; lines: OpeningLine[] } | undefined;
  const lines = () => {
    const path = openingsPath(dbPath), mtime = statSync(path).mtimeMs;
    if (!catalog || catalog.path !== path || catalog.mtime !== mtime) catalog = { path, mtime, lines: parseOpeningLines(readFileSync(path, "utf8")) };
    return catalog.lines;
  };
  const score = (value: Score | null) => value?.mate !== null && value?.mate !== undefined ? `Mate ${value.mate} (White)` : value?.cp !== null && value?.cp !== undefined ? `${value.cp >= 0 ? "+" : ""}${(value.cp / 100).toFixed(2)} pawns (White)` : "No evaluation";
  return {
    "/api/openings": route("GET", () => Response.json({ lines: lines() })),
    "/api/openings/prep": route("POST", async req => {
      const input = await readJson(req, inputSchema), line = lines().find(line => line.id === input.id);
      if (!line || input.ply > line.uci.length) throw new AppError("bad_request", "Choose a valid opening position");
      if (!prep) throw new AppError("internal", "Opening prep requires local SQLite storage");
      const saved = settings(), options = { depth: saved.prepDepth, multipv: saved.multipv, ...(saved.prepMovetime ? { movetime: saved.prepMovetime } : {}) };
      const positions = [Position.fromStrictFen(START_FEN)];
      for (const uci of line.uci) positions.push(positions.at(-1)!.play(uci));
      return sse(req, async (signal, send) => {
        await prefetchLine(input.ply, positions.length, signal, async ply => {
          const pos = positions[ply]!;
          const search = (position: Position, stage: string): Promise<AnalysisResult> => {
            send("prep", { kind: "working", ply, stage });
            return prep.analyze(position.fen(), { ...options, signal }, progress => send("prep", { kind: "progress", ply, progress }));
          };
          const analysis = await search(pos, "Position");
          send("prep", { kind: "analysis", ply, analysis });
          const rootPacket = buildEvidencePacket(pos, analysis), rootContext = verificationContext(rootPacket);
          const sections: PrepSection[] = [];
          const bookUci = line.uci[ply]; let comparison: PrepResult["comparison"] = null;
          if (bookUci) {
            const after = await search(positions[ply + 1]!, "Book continuation");
            const packet = buildEvidencePacket(pos, analysis, bookUci, undefined, undefined, after), context = verificationContext(packet);
            sections.push({ title: "Book move · verified purpose", evaluation: score(analysis.lines.find(l => l.move.uci === bookUci)?.score ?? after.score), ...prepWalkthrough(packet, context) });
            const continuation = buildEvidencePacket(positions[ply + 1]!, after);
            sections.push({ title: "After the book move · think through the reply", evaluation: score(after.score), ...prepWalkthrough(continuation, verificationContext(continuation)) });
            const best = analysis.lines[0];
            if (best && best.move.uci !== bookUci) {
              const bookScore = analysis.lines.find(l => l.move.uci === bookUci)?.score ?? after.score;
              const gap = (best.score.winPct - (bookScore?.winPct ?? best.score.winPct)) * (pos.turn === "w" ? 1 : -1);
              // Negative horizon differences are shown honestly rather than claimed as a preference.
              comparison = { book: { text: `You played ${packet.playedMove!.move.san}.`, moveRefs: context.moveRefs(`You played ${packet.playedMove!.move.san}.`).moveRefs }, best: { text: `Let's start with ${best.move.san}.`, moveRefs: rootContext.moveRefs(`Let's start with ${best.move.san}.`).moveRefs }, difference: gap > 0 ? `${gap.toFixed(1)} expected-score percentage points` : null };
            }
          }
          for (const alternative of analysis.lines) {
            const gap = ((analysis.lines[0]?.score.winPct ?? alternative.score.winPct) - alternative.score.winPct) * (pos.turn === "w" ? 1 : -1);
            const comparison = alternative.rank > 1 ? ` · ${Math.abs(gap).toFixed(1)} expected-score points ${gap >= 0 ? "below" : "above"} first choice for ${pos.turn === "w" ? "White" : "Black"}` : "";
            sections.push({ title: `Engine alternative ${alternative.rank}`, evaluation: score(alternative.score) + comparison, ...prepAlternative(rootPacket, alternative.rank, verificationContext) });
          }
          const candidate = naturalCandidate(pos, [bookUci ?? "", ...analysis.lines.map(l => l.move.uci)]);
          if (candidate) {
            const after = await search(pos.play(candidate.uci), "Natural-looking candidate");
            const packet = buildEvidencePacket(pos, analysis, candidate.uci, undefined, undefined, after);
            sections.push({ title: packet.playedMove!.facts.refutation ? "Natural-looking mistake · verified refutation" : "Natural-looking candidate · no verified refutation", evaluation: `${score(after.score)} · heuristic selection, not human frequency`, ...prepWalkthrough(packet, verificationContext(packet)) });
          }
          send("prep", { kind: "result", ply, result: { analysis, sections, comparison } satisfies PrepResult });
        });
      });
    }),
  };
}
