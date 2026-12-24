import { prepMemoryRoutes } from "./prep-memory-routes";
import { z } from "zod";
import type { Database } from "bun:sqlite";
import { AppError } from "../../shared/errors";
import { sse } from "./sse";
import type { Analyzer } from "../engine/analyze";
import type { PrepAnalysis } from "../engine/prep";
import { explore, startExploration, graftExploration, repertoireMoves } from "../prep/explore";
import { middlegameInsights } from "../prep/insights";
import { Position } from "../chess/position";
import { uciMoveSchema } from "../../shared/schemas";
import { chapterInputSchema, exploreOptionsSchema, graftBranchRequestSchema, graftTranspositionRequestSchema, sharedPositionsRequestSchema, variationsRequestSchema } from "../../shared/prep";
import { variationGroups } from "../prep/variations";
import { findSharedPositions, graftLine, graftTransposition, sharedQueries } from "../prep/transpositions";
import { treeToPgn } from "../../shared/move-tree";
import { studiesRepository } from "../db/repos/studies";
import { loadTheory } from "../prep/theory";
import { chapterFromLines, curatedSeeds, openingStarters, starterSeed } from "../prep/seeds";
import { addLine, nodeAt } from "../../shared/move-tree";
import { canonicalChapter, importChapters } from "../prep/studies";
import { readJson } from "./middleware";

type Route = (methods: string, handler: (req: Request) => Response | Promise<Response>) => (req: Request) => Promise<Response>;
const titleSchema = z.object({ title: z.string().trim().min(1).max(180) }).strict();
export function prepRoutes(db: Database | null, route: Route, theoryPath?: () => string, analyzer?: Analyzer, engine?: PrepAnalysis) {
  const repo = () => { if (!db) throw new AppError("internal", "Study storage unavailable"); return studiesRepository(db); };
  const id = (req: Request) => decodeURIComponent(new URL(req.url).pathname.split("/")[4]!);
  const theory = () => { if (!theoryPath) throw new AppError("internal", "Opening source unavailable"); return loadTheory(theoryPath()); };
  let active: AbortController | null = null;
  return {
    ...prepMemoryRoutes(db, route, theory, engine),
    "/api/prep/position": route("POST", async req => {
      const input = await readJson(req, z.object({ fen: z.string().max(180), moves: z.array(uciMoveSchema).max(600).default([]) }).strict());
      let pos = Position.fromStrictFen(input.fen); const history = [];
      for (const uci of input.moves) { const move = pos.legalMoves().find(move => move.uci === uci); if (!move) throw new AppError("illegal_move", "Illegal prep move"); pos = pos.play(uci); history.push({ uci, san: move.san, fen: pos.fen() }); }
      return Response.json({ view: pos.view(), history, theory: theory().at(pos.fen()), insights: middlegameInsights(pos) });
    }),
    // Pure lookups over the bundled CC0 catalog and saved chapters; never starts the engine.
    "/api/prep/shared-positions": route("POST", async req => {
      const input = await readJson(req, sharedPositionsRequestSchema), storage = repo(), chapter = storage.chapter(input.chapterId);
      const chapters = storage.list().flatMap(study => storage.chapters(study.id));
      const seen = new Set<string>(), explored = storage.explorations(chapter.id).flatMap(snapshot => snapshot.results).filter(result => !seen.has(result.path.join(" ")) && !!seen.add(result.path.join(" ")));
      return Response.json(findSharedPositions({ theory: theory(), chapter, chapters, queries: sharedQueries(chapter, input.path, explored, input.pvLines) }));
    }),
    "/api/prep/variations": route("POST", async req => {
      const input = await readJson(req, variationsRequestSchema), storage = repo(), chapter = storage.chapter(input.chapterId);
      const explored = storage.explorations(chapter.id).flatMap(snapshot => snapshot.results);
      return Response.json(variationGroups({ chapter, path: input.path, theory: theory(), explored }));
    }),
    "/api/prep/graft-branch": route("POST", async req => {
      const input = await readJson(req, graftBranchRequestSchema);
      return Response.json(graftLine(repo().chapter(input.chapterId), input.route, input.line, input.source === "book" ? "theory" : "engine"));
    }),
    "/api/prep/graft-transposition": route("POST", async req => {
      const input = await readJson(req, graftTranspositionRequestSchema), chapter = repo().chapter(input.chapterId);
      return Response.json(graftTransposition(chapter, { mode: input.mode, route: input.route, alt: input.alt, continuations: input.continuations }));
    }),
    "/api/prep/explorations": route("GET", req => Response.json(repo().explorations(new URL(req.url).searchParams.get("chapterId") ?? ""))),
    "/api/prep/explore": route("POST", async req => {
      if (!engine) throw new AppError("engine_unavailable", "Prep engine unavailable");
      const input = await readJson(req, z.object({ chapterId: z.string(), path: z.array(uciMoveSchema).max(600).default([]), options: exploreOptionsSchema.prefault({}), resumeId: z.string().optional() }).strict());
      const storage = repo(), chapter = storage.chapter(input.chapterId), book = theory();
      const snapshot = input.resumeId ? storage.exploration(input.resumeId) : startExploration(chapter, input.path, input.options);
      if (snapshot.chapterId !== chapter.id) throw new AppError("bad_request", "Wrong exploration chapter");
      active?.abort(); const controller = new AbortController(); active = controller;
      return sse(req, async (requestSignal, send) => {
        const signal = AbortSignal.any([requestSignal, controller.signal]);
        const preparedChapters = storage.list().flatMap(study => storage.chapters(study.id));
        try {
          await explore(chapter, snapshot, engine, book, fen => repertoireMoves(preparedChapters, fen), signal, (state, result, remaining) => {
            db!.transaction(() => {
              if (result) {
                const latest = storage.chapter(chapter.id);
                if (latest.initialFen !== chapter.initialFen) throw new AppError("bad_request", "Chapter starting position changed; start a new exploration");
                const merged = graftExploration(latest, result, state.options, remaining);
                const saved = storage.save(latest.id, latest.revision, merged); send("chapter", saved);
              }
              storage.saveExploration(state);
            })();
          }, send);
        } finally { if (active === controller) active = null; }
      });
    }),
    "/api/prep/seed": route("POST", () => {
      const storage = repo(); const catalog = theory().lines;
      const planned = (["w", "b"] as const).map(color => ({ color, chapters: curatedSeeds(catalog, color) }));
      const result = db!.transaction(() => planned.map(({ color, chapters }) => {
        const studyId = `prep-seed-${color}`;
        if (!storage.list().some(study => study.id === studyId)) storage.create(`${color === "w" ? "White" : "Black"} · Mainstream starter repertoire`, studyId);
        const existing = new Set(storage.chapters(studyId).map(chapter => chapter.id)); let created = 0;
        for (const item of chapters) if (!existing.has(item.id)) { storage.add(item.chapter, item.id); created++; }
        return { studyId, created, total: chapters.length };
      }))();
      return Response.json(result);
    }),
    "/api/prep/starters": route("GET, POST", async req => {
      if (req.method === "GET") return Response.json(openingStarters(theory().lines));
      const { label } = await readJson(req, z.object({ label: z.string().max(80) }).strict());
      const seed = starterSeed(theory().lines, label); if (!seed) throw new AppError("not_found", "Opening not found");
      const storage = repo();
      db!.transaction(() => {
        if (!storage.list().some(study => study.id === seed.studyId)) storage.create(`${seed.color === "w" ? "White" : "Black"} openings`, seed.studyId);
        if (!storage.chapters(seed.studyId).some(chapter => chapter.id === seed.id)) { storage.add(seed.chapter, seed.id); return; }
        // An existing chapter keeps every edit; the card's moves are only added if they are missing.
        const chapter = storage.chapter(seed.id);
        if (chapter.initialFen !== seed.chapter.initialFen || nodeAt(chapter, seed.moves.uci)) return;
        let pos = Position.fromStrictFen(chapter.initialFen);
        const entries = seed.moves.uci.map((uci, index) => { pos = pos.play(uci); return { uci, san: seed.moves.sans[index]!, fen: pos.fen() }; });
        storage.save(chapter.id, chapter.revision, { ...chapter, children: addLine(chapter, [], entries).children });
      })();
      return Response.json({ studyId: seed.studyId, chapterId: seed.id, uci: seed.moves.uci });
    }),
    "/api/prep/from-opening": route("POST", async req => {
      const input = await readJson(req, z.object({ studyId: z.string(), openingId: z.string(), repertoire: z.enum(["w", "b"]).nullable().default(null) }).strict());
      const line = theory().lines.find(line => line.id === input.openingId); if (!line) throw new AppError("not_found", "Opening line not found");
      return Response.json(repo().add(chapterFromLines(input.studyId, line.name, [line], input.repertoire)));
    }),
    "/api/prep/studies": route("GET, POST", async req => req.method === "GET" ? Response.json(repo().list()) : Response.json(repo().create((await readJson(req, titleSchema)).title))),
    "/api/prep/studies/:id": route("GET, PUT, DELETE", async req => {
      const storage = repo(), key = id(req);
      if (req.method === "DELETE") { storage.remove(key); return Response.json({ deleted: true }); }
      if (req.method === "PUT") {
        const input = await readJson(req, z.object({ title: titleSchema.shape.title.optional(), chapterIds: z.array(z.string()).max(2000).optional() }).strict());
        if (input.title) storage.rename(key, input.title); if (input.chapterIds) storage.reorder(key, input.chapterIds);
      }
      return Response.json({ study: storage.study(key), chapters: storage.chapters(key) });
    }),
    "/api/prep/chapters": route("POST", async req => Response.json(repo().add(canonicalChapter(await readJson(req, chapterInputSchema))))),
    "/api/prep/chapters/:id": route("GET, PUT, DELETE", async req => {
      const storage = repo(), key = id(req);
      if (req.method === "DELETE") { storage.removeChapter(key); return Response.json({ deleted: true }); }
      if (req.method === "GET") return Response.json(storage.chapter(key));
      const input = await readJson(req, chapterInputSchema.extend({ revision: z.number().int().nonnegative() }));
      return Response.json(storage.save(key, input.revision, canonicalChapter(input)));
    }),
    "/api/prep/import": route("POST", async req => {
      const input = await readJson(req, z.object({ studyId: z.string().min(1), pgn: z.string().min(1), repertoire: z.enum(["w", "b"]).nullable().optional() }).strict());
      const storage = repo(); storage.study(input.studyId);
      const chapters = importChapters(input.pgn, input.studyId, input.repertoire);
      return Response.json(db!.transaction(() => chapters.map(chapter => storage.add(chapter)))());
    }),
    "/api/prep/export": route("GET", req => {
      const storage = repo(), studyId = new URL(req.url).searchParams.get("studyId") ?? "";
      const pgn = storage.chapters(studyId).map(chapter => treeToPgn(chapter, chapter.initialFen, { ...chapter.headers, Event: storage.study(studyId).title, ChapterName: chapter.title, ...(chapter.repertoire ? { Repertoire: chapter.repertoire } : {}) })).join("\n");
      return new Response(pgn, { headers: { "Content-Type": "application/x-chess-pgn; charset=utf-8", "Content-Disposition": "attachment; filename=study.pgn" } });
    }),
  };
}
