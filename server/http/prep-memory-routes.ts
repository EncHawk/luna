import { z } from "zod";
import type { Database } from "bun:sqlite";
import type { PrepAnalysis } from "../engine/prep";
import type { Chapter } from "../../shared/prep";
import { exploreOptionsSchema, prepFen } from "../../shared/prep";
import { AppError } from "../../shared/errors";
import { uciMoveSchema } from "../../shared/schemas";
import type { AnalysisResult, ReviewPly } from "../../shared/types";
import { addLine } from "../../shared/move-tree";
import { Position } from "../chess/position";
import { studiesRepository } from "../db/repos/studies";
import { memoryRepository } from "../db/repos/prep-memory";
import { gamesRepository } from "../db/repos/games";
import { cardsRepository } from "../db/repos/cards";
import { prepRepository } from "../db/repos/opening-prep";
import { positionAt, repertoireIndex, tagNewNodes } from "../prep/explore";
import { observation, assessObservation } from "../prep/memory";
import type { Theory } from "../prep/theory";
import { buildEvidencePacket } from "../facts";
import { verificationContext } from "../facts/narration";
import { prepWalkthrough } from "../narrator/prep";
import { readJson } from "./middleware";
type Route = (methods: string, handler: (req: Request) => Response | Promise<Response>) => (req: Request) => Promise<Response>;
export function prepMemoryRoutes(database: Database | null, route: Route, theory: () => Theory, engine?: PrepAnalysis) {
  const db = () => { if (!database) throw new AppError("internal", "Memory storage unavailable"); return database; };
  const chapters = () => { const repo = studiesRepository(db()); return repo.list().flatMap(s => repo.chapters(s.id)); };
  const membership = (all: Chapter[], side: Chapter["repertoire"], fen: string) => {
    const selected = all.filter(c => !side || c.repertoire === side), index = repertoireIndex(selected), prepared = repertoireIndex(selected, true);
    const keys = side ? [`${side}:${prepFen(fen)}`] : [`w:${prepFen(fen)}`, `b:${prepFen(fen)}`];
    return { repertoireMoves: new Set(keys.flatMap(key => [...(index.get(key) ?? [])])), preparedMoves: new Set(keys.flatMap(key => [...(prepared.get(key) ?? [])])) };
  };
  return {
    "/api/prep/memory": route("GET", () => Response.json(memoryRepository(db()).list())),
    "/api/prep/record": route("POST", async req => {
      const input = await readJson(req, z.object({ id: z.string().uuid(), chapterId: z.string(), path: z.array(uciMoveSchema).max(599), move: uciMoveSchema, options: exploreOptionsSchema.prefault({}) }).strict());
      const storage = studiesRepository(db()), chapter = storage.chapter(input.chapterId), memory = memoryRepository(db()), pos = positionAt(chapter, input.path), after = pos.play(input.move), book = theory().at(pos.fen());
      const common = { id: input.id, chapterId: chapter.id, fen: pos.fen(), move: input.move, side: chapter.repertoire, bookKnown: book.known, bookMoves: book.moves.map(move => move.uci), ...membership(chapters(), chapter.repertoire, pos.fen()), source: "practice" as const, sourceId: input.id };
      const pending = memory.record(observation(common));
      // Persist the played branch before waiting for the engine, so cancellation never loses a move.
      const entries = []; let position = Position.fromStrictFen(chapter.initialFen);
      for (const uci of [...input.path, input.move]) { const move = position.legalMoves().find(move => move.uci === uci)!; position = position.play(uci); entries.push({ uci, san: move.san, fen: position.fen() }); }
      const tree = tagNewNodes(addLine(chapter, [], entries), chapter, "practice"); storage.save(chapter.id, chapter.revision, { ...chapter, children: tree.children });
      let before: AnalysisResult | null = null, next: AnalysisResult | null = null, notice = "";
      if (engine && pending.classification === null) {
        const controller = new AbortController(), timer = setTimeout(() => controller.abort(), input.options.totalMs), signal = AbortSignal.any([req.signal, controller.signal]);
        const opts = { depth: input.options.depth, multipv: input.options.multipv, ...(input.options.movetime ? { movetime: input.options.movetime } : {}), ...(input.options.nodes ? { nodeLimit: input.options.nodes } : {}), signal };
        try {
          before = await engine.analyze(pos.fen(), opts); next = await engine.analyze(after.fen(), opts);
          if (input.options.prefetch && next.lines[0]) await engine.analyze(after.play(next.lines[0].move.uci).fen(), opts);
        } catch (error) { if (req.signal.aborted) throw error; notice = "Move saved; engine verdict pending. Retry assessment when the engine is available or increase the budget."; }
        finally { clearTimeout(timer); }
      }
      const result = before && next ? memory.record(observation(common, before, next)) : pending;
      const packet = before && next ? buildEvidencePacket(pos, before, input.move, undefined, undefined, next) : null;
      return Response.json({ observation: result, chapter: storage.chapter(chapter.id), view: after.view(), analysis: before, afterAnalysis: next, narration: packet ? prepWalkthrough(packet, verificationContext(packet)) : null, notice });
    }),
    "/api/prep/assess": route("POST", async req => {
      if (!engine) throw new AppError("engine_unavailable", "Prep engine unavailable");
      const input = await readJson(req, z.object({ observationId: z.string(), options: exploreOptionsSchema.prefault({}) }).strict());
      const memory = memoryRepository(db()), item = memory.get(input.observationId), pos = Position.fromStrictFen(item.fen), controller = new AbortController();
      const timer = setTimeout(() => controller.abort(), input.options.totalMs), signal = AbortSignal.any([req.signal, controller.signal]);
      const opts = { depth: input.options.depth, multipv: input.options.multipv, ...(input.options.movetime ? { movetime: input.options.movetime } : {}), ...(input.options.nodes ? { nodeLimit: input.options.nodes } : {}), signal };
      try {
        const before = await engine.analyze(pos.fen(), opts), after = await engine.analyze(pos.play(item.move).fen(), opts);
        return Response.json(memory.record(assessObservation(item, before, after)));
      } finally { clearTimeout(timer); }
    }),
    "/api/prep/review": route("POST", async req => {
      const { observationId } = await readJson(req, z.object({ observationId: z.string() }).strict()), item = memoryRepository(db()).get(observationId);
      if (!item.bestMove || !item.accepted?.length || item.classification === null) throw new AppError("bad_request", "Assess this position before creating a review card");
      return Response.json(cardsRepository(db()).add([{ fen: prepFen(item.fen) + " 0 1", bestUci: item.bestMove, accepted: item.accepted, playedUci: item.move, tags: ["positional"], phase: "opening", gameId: null, ply: null }]));
    }),
    "/api/prep/scan": route("POST", async req => {
      const input = await readJson(req, z.object({ side: z.enum(["w", "b"]).optional(), maxPlies: z.number().int().min(1).max(80).default(30), offset: z.number().int().min(0).default(0), limit: z.number().int().min(1).max(200).default(50), options: exploreOptionsSchema.prefault({}) }).strict());
      const all = chapters(), memory = memoryRepository(db()), games = gamesRepository(db()).list(input.limit, input.offset), cache = prepRepository(db()); let created = 0, pending = 0, skippedUnknownSide = 0;
      const indexes = { w: { rep: repertoireIndex(all.filter(c => c.repertoire === "w")), prepared: repertoireIndex(all.filter(c => c.repertoire === "w"), true) }, b: { rep: repertoireIndex(all.filter(c => c.repertoire === "b")), prepared: repertoireIndex(all.filter(c => c.repertoire === "b"), true) } };
      const cachedMembership = (side: "w" | "b", fen: string) => ({ repertoireMoves: indexes[side].rep.get(`${side}:${prepFen(fen)}`) ?? new Set<string>(), preparedMoves: indexes[side].prepared.get(`${side}:${prepFen(fen)}`) ?? new Set<string>() });
      const opts = { depth: input.options.depth, multipv: input.options.multipv, ...(input.options.movetime ? { movetime: input.options.movetime } : {}), ...(input.options.nodes ? { nodeLimit: input.options.nodes } : {}) };
      for (const summary of games) {
        req.signal.throwIfAborted(); const game = gamesRepository(db()).get(summary.id), side = game.side ?? input.side;
        if (!side) { skippedUnknownSide++; continue; }
        const saved = db().query<{ ply_json: string }, [string]>("SELECT p.ply_json FROM review_plies p JOIN reviews r ON r.id=p.review_id WHERE r.game_id=? ORDER BY r.depth DESC").all(game.id).map(row => JSON.parse(row.ply_json) as ReviewPly);
        for (const ply of game.plies.slice(0, input.maxPlies)) {
          const pos = Position.fromStrictFen(ply.fenBefore), book = theory().at(pos.fen()), sourceId = `${game.id}:${ply.ply}`;
          const reviewed = saved.find(p => p.ply === ply.ply && p.uci === ply.uci && prepFen(p.fenBefore) === prepFen(pos.fen()));
          const before = reviewed?.analysis ?? cache.get(pos.fen(), opts), after = reviewed?.afterAnalysis ?? cache.get(ply.fenAfter, opts);
          const owner = all.find(c => c.repertoire === side) ?? null;
          const value = observation({ id: crypto.randomUUID(), chapterId: owner?.id ?? null, fen: pos.fen(), move: ply.uci, side, bookKnown: book.known, bookMoves: book.moves.map(m => m.uci), ...cachedMembership(side, pos.fen()), source: "game", sourceId }, before, after);
          if (!memory.find("game", sourceId)) created++; if (!before || !after) pending++; memory.record(value);
        }
      }
      return Response.json({ games: games.length, created, pending, skippedUnknownSide, nextOffset: input.offset + games.length, hasMore: games.length === input.limit });
    }),
  };
}
