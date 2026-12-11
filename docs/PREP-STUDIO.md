# Prep Studio (contract v1)

A local study/repertoire workspace, inspired by Study workflows and implemented in luna's own code. The CC0 opening names/lines are data; no Lichess code, assets, branding, online explorer or game-database download is used. Continual learning means saved repertoire and practice insights, never model training. Narration is on-screen text only.

## Storage and portable contracts

All JSON uses camelCase, UCI moves, SAN for display, standard FEN, epoch milliseconds, and `w`/`b` colours. Position identity is canonical FEN's first four fields; clocks remain in replay/export FENs. Never infer moves from prose. Every move is replayed and SAN/FEN regenerated on the server. Import/save bounds: 1 MB PGN, 5,000 nodes/chapter, 600 plies, comments 4,000 characters. Conflicting chapter revisions return an error rather than silently overwriting another editor.

- Study: `{id,title,createdAt,updatedAt}`; chapters belong to a study and can be ordered, renamed and deleted.
- Chapter: `{id,studyId,title,revision,repertoire:"w"|"b"|null,initialFen,headers,children,rootComment,rootShapes}`. Children use luna's existing `MoveNode`: `{id,uci,san,fen,comment?,nags?,shapes?,children}`. IDs are dot-joined UCI paths. First child is main line; siblings are variations. Each node's annotations describe its resulting position. NAGs 1–6 map to `! ? !! ?? !? ?!`.
- Shape: `{from:"e2",to:"e4",brush:"green"}`; equal squares mean a circle; brushes are green/red/blue/yellow. PGN exports arrows as `[%cal Ge2e4]`, circles as `[%csl Rd4]`, retaining comments, variations, NAGs and setup headers. Root annotations round-trip too.
- Exploration budget: `{depth:18,multipv:3,movetime:500,maxPositions:8,maxPlies:4,branching:2,totalMs:8000,prefetch:0}`. A nonzero time budget caps each search; zero selects depth. Defaults are deliberately small; depth is configurable up to 30. Threads/hash remain the existing pool configuration (default one thread, 64 MB).
- Exploration snapshot: `{id,chapterId,options,frontier:[{path,ply}],visited:[fenKey],results:[{path,analysis,insights,narration}],status}`. Each completed position is persisted before scheduling another. Cancelled/running snapshots can resume on explicit action after restart. Analysis cache keys include FEN, depth, MultiPV and search budget. Search results are replay-validated; partial interrupted searches are not marked complete.
- Insight: `{id,kind,fen,text,squares,source,moveRefs?}`. Kinds include critical, novelty, surprise, trap, evalSwing, structure and plan. Sources distinguish deterministic board facts, engine evidence and heuristic candidates. New structure/plan descriptions are deterministic observations; causal claims require existing verified facts. Move prose uses verified MoveRefs (`fenBefore`, UCI/SAN line, text offsets) and the existing hover delegate.
- Observation: `{id,chapterId,fen,move,source:"practice"|"game",sourceId?,classification?,loss?,flags,book,repertoire,createdAt}`. Flags: leftTheory, repertoireDeviation, engineMistake, unpreparedSurprise. Per-position memory: `{fen,seenCount,errorCount,lastSeen,recentLoss,previousLoss,trend}`. Unknown engine verdicts stay explicitly pending. Repeat imported-game scans are idempotent; deliberate repeat practice increments seen/error counts.

Fixture examples: root FEN `rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1`; path `["e2e4","c7c5"]`; a chapter with main `e4 e5` and side line `e4 c5`, comment `Central space`, NAG 5 and green arrow e2–e4. Illegal `e2e5` must be rejected. Clock-only changes share analysis/memory keys. Tests provide complete JSON fixtures and round-trip assertions.

## Explicit exploration algorithm

Explore starts at the selected node (the book-line endpoint is the suggested starting point). A persistent breadth-first frontier explores the top `branching` MultiPV candidates to `maxPlies`, bounded by `maxPositions` and the wall-clock `totalMs`. The current position is always first. One serialized PrepAnalysis worker leases existing engine-pool capacity; it never starts its own engine. Deduplicate transpositions by normalized FEN. Insert validated PVs as study variations, preserving user annotations; use chapter revision checks for safe saves. Optional next-move prefetch is limited to one extra position within the same budget. There is no timer, scheduler or always-on exploration. Leaving the page/cancelling aborts the active search and stops the queue. Resume reuses completed SQLite analysis and the persisted frontier.

Critical: large mover-relative expected-score gap between first/second PV (15 points). Novelty: a legal engine best move outside the CC0 position's continuations. Opponent surprise: a non-book, non-repertoire candidate within 5 expected-score points of best when the opponent moves. A naturalCandidate try is explicitly heuristic, and is called a trap/refutation only when an analysed reply and existing loss thresholds support it. Eval swings compare successive analysed positions in the player's perspective. Score comparisons retain achieved depth/time metadata and never pretend that different search horizons prove a forced win.

## Middlegame and memory

At explored positions and line endpoints, detect exact pawn-pattern predicates: isolated queen pawn, hanging c/d pawns, Carlsbad-type c/d asymmetry, Maroczy e4/c4 bind, hedgehog a6/b6/d6/e6 formation, open/closed centre, French d4/e5 vs d5/e6 chains, and King's Indian d5/e4 vs d6/e5 chains (also mirrored). Labels say pattern/formation, not historical opening identity. Reuse existing structure/activity/king-safety facts for files, outposts, development and material. Pawn breaks are legal pawn moves that contact an enemy pawn; weak-square candidates and mobility counts are board observations, not guaranteed plans. Explanatory text remains within the verified prep narrator; no core narrator files are changed.

Playing a move saves its before-position, book/repertoire membership and an engine assessment using review classification thresholds. Opponent moves are judged relative to the chapter's repertoire colour. The problem panel ranks recurring errors/deviations and shows seen/error counts and loss trend. Explicit “Add to review” creates existing deck cards with the best/accepted moves, deduplicated by position; existing SM-2 grading/scheduling remains authoritative. Explicit “Scan imported games” replays already-local games against the repertoire, records opening deviations/surprises, and uses saved review/cache verdicts when available; unknown verdicts are never fabricated. Scanning does not fetch games or silently run a batch of engine searches.

## HTTP JSON / SSE surface

`/api/prep/studies` GET/POST; `/api/prep/studies/:id` GET/DELETE; `/api/prep/chapters` POST; `/api/prep/chapters/:id` GET/PUT/DELETE. PUT requires the current revision. `/api/prep/import` POST imports PGN chapters; `/api/prep/export?studyId=` GET exports study PGN. `/api/prep/seed` POST idempotently creates curated White/Black starter studies from the vendored catalog (curated mainstream names, never frequency statistics). `/api/prep/position` POST returns legal board state, theory continuations and deterministic insights. `/api/prep/explore` POST streams progress/completed positions/snapshot via SSE and accepts a snapshot ID to resume. `/api/prep/memory` GET; `/api/prep/record` POST; `/api/prep/scan` POST; `/api/prep/review` POST. Errors use luna's existing JSON error envelope. Kotlin can reuse these shapes and fixtures without React, SQLite-driver or engine-process details.

## One board, desktop and phone

Keep `#/openings` and the existing app header; title becomes Prep Studio. Desktop: chapter/study selector, board, engine/move tree, and collapsible Theory / Explore / Insights / Memory / Annotations panels. Phone/narrow: board first, selectors and engine status stay compact, panels stack/scroll inside the shared frame; no hover-only controls. SAN input, board keyboard, move-tree buttons, labelled settings, explicit save/conflict status, visible focus and focus previews work without a pointer. Right-drag/right-click draws persisted shapes; equivalent labelled square/colour fields permit keyboard annotation. Reduced motion and existing board assets/palettes are retained.

## Milestones and validation

0. This specification, then implementation without an approval pause.
1. Study/chapter SQLite CRUD and revision checks, annotated PGN round-trip and board-shape persistence.
2. Idempotent curated seeds for both repertoire colours, each verified against committed opening data.
3. Explicit resumable budgeted discovery, cache/transposition/cancel tests with fake analysis.
4. Deterministic middlegame patterns/facts and isolated verified text walkthroughs.
5. Observation/memory aggregates, local-game scans and existing SM-2 deck integration.
6–7. Integrated responsive board UX and portable contracts/fixtures; focused tests/typecheck/import checks per milestone, final full suite and real browser/Stockfish pass only in the granted heavy slot. No installs, downloads, pushes or PRs.
