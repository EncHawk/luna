# Talking Stockfish: Spec

Dec 9, 2026 · @Dilip Kumar R

## Overview

Talking Stockfish is a local Bun web app in which Stockfish and deterministic chess code produce every chess fact, and a language model only turns those facts into coaching. The engine is the brain, the LLM is the mouth, and a verifier sits between them so the mouth cannot invent a pin that is not on the board.

**Goals**

- Paste a FEN or PGN, or play moves on a board, and see engine lines with plain-language explanations.
- Explain why a move is best, why the move you played lost, and which threat you ignored.
- Teach by asking: you guess the move first, then the system reveals and critiques it.
- Turn your own blunders into spaced-repetition puzzles.
- Show what a human at a chosen rating would play beside what Stockfish plays.

**Non-goals for v1**

- Playing timed games against the engine, accounts, multiplayer, or cloud hosting.
- Chess960 and other variants, opening-book explorers, mobile-polished layouts.
- Training or fine-tuning any model.

**Design rules**

1. The LLM never receives a bare FEN as its only input and never judges a position. It receives an evidence packet computed by code.
2. Every claim in an explanation is typed, and code checks it before the UI marks it verified.
3. The backend computes everything about a position (legal moves, board representation, status). The frontend only renders it.
4. The server binds to 127.0.0.1 and the narrator model runs on the same machine, so no position or game leaves it.
5. Same FEN plus same settings gives the same evidence packet, so results are cacheable and testable.

**User stories**

| # | As a learner I want to | So that I |
| --- | --- | --- |
| 1 | paste a FEN and see the top 3 lines explained | understand a position from a book or a game |
| 2 | click a PV line and watch it play on the board | see the idea, not only the notation |
| 3 | toggle the opponent's threat | learn what my move had to stop |
| 4 | import a PGN or a Lichess game and get a review | find where the game turned |
| 5 | guess before the reveal | train recall instead of passive reading |
| 6 | compare the engine move with a 1100-rated human move | learn which moves are natural and which are hard |
| 7 | drill my own past blunders | stop repeating them |

## Architecture

The browser talks only to one Bun server over REST and SSE; the server gets lines from Stockfish, computes facts in code, and sends those facts to an LLM only for wording.

&#91;embedded content: system architecture · 1 server, 3 external services\]

Solid arrows are calls and dashed boxes are separate processes or network services. The narrator is the only component that reaches an LLM, so every chess fact comes from Stockfish or from code.

**Process model**

- One Bun process runs the HTTP server, the chess core, the fact extractor, the narrator and the SQLite connection.
- Stockfish runs as N child processes owned by the engine pool. lc0 with Maia and the llama-server that hosts the narrator model are further child processes; the narrator's server starts on first use.
- Bun's asynchronous I/O handles streaming, and the CPU work in the fact extractor is small, so no worker threads are planned.
- Every request carries an AbortSignal tied to the client connection. It passes down through the pool, which sends `stop` to Stockfish, and through the narrator, which cancels the model call.

**Request flow for "Explain this position"**

1. The browser posts `/api/explain` with the FEN, question type and level.
2. The routes validate the body with zod and canonicalize the FEN through the chess core.
3. The engine layer returns the analysis (cache hit or a MultiPV 3 search) and the threat probes at depth 14.
4. The fact extractor builds the evidence packet.
5. The narrator ranks claims in code, verifies them, streams the prose from the local model, and post-checks the text.
6. The routes stream `evidence`, `claims`, `token`, `postcheck` and `done` events to the browser, and the narration cache stores the result.

**Dependency rules**

| Folder | May import |
| --- | --- |
| shared | nothing |
| server/chess | shared |
| server/engine | shared, chess |
| server/facts | shared, chess, engine types |
| server/narrator | shared, facts types |
| server/training, review, importers | shared, chess, engine, facts, narrator |
| server/http | everything in server |
| web | shared only, never server |

A script in `scripts/` scans imports and fails `bun run test` on any import outside this table or any cycle.

## Tech stack and repo layout

The app is one Bun package with three top-level folders (shared, server, web) in strict TypeScript, so every type flows from the API to the UI without duplication.

| Layer | Choice | Why |
| --- | --- | --- |
| Runtime | Bun 1.x | One tool for HTTP server, subprocesses, SQLite, tests and frontend bundling |
| Server | Bun.serve with a route table | Native SSE via streamed Response, no framework needed |
| Chess rules | chessops | FEN, SAN, PGN, attack sets and setup validation; used on the server only, so the browser holds no rules engine |
| Engine | Stockfish 16 or newer over UCI | Needs MultiPV and WDL output (UCI\_ShowWDL) |
| Human-like engine | lc0 with Maia weights (optional) | Predicts what a human of a given rating plays |
| LLM | llama.cpp llama-server with an installed GGUF model (LFM2 or Gemma 4 class) | Runs offline, streams tokens, supports grammar-constrained output |
| Database | bun:sqlite, one file | Cache, games, reviews, cards, settings |
| Validation | zod schemas in shared/ | One schema validates server input and types client calls |
| Frontend | React 18 + Zustand, custom SVG board | No chess UI kit, full control of arrows and overlays |
| Tests | bun test | Unit, integration with a fake UCI engine, narrator eval harness |

**Directory tree and responsibilities**

```text
talking-stockfish/
  package.json, bunfig.toml, tsconfig.json, .env.example, README.md, models/ (GGUF weights and manifest.json)
  shared/
    types.ts            domain and API types, single source of truth
    schemas.ts          zod schemas for every request and response
    constants.ts        piece values, classification thresholds, defaults
    errors.ts           error codes and the ApiError shape
    winprob.ts          centipawn and WDL to win percentage, used by server and eval bar
  server/
    index.ts            entry: load config, open db, start engine pool, Bun.serve
    config.ts           parse and validate environment variables
    log.ts              leveled structured logger
    http/
      routes.ts         route table: method + path to handler
      middleware.ts     request id, JSON parse + zod validation, error mapper, rate limit
      sse.ts            SSE writer with heartbeat and abort handling
      handlers/         health, position, analyze, explain, review, socratic,
                        humanlike, deck, games, imports, settings (one file each)
    chess/
      position.ts       Position class over chessops: parse, legal moves, play, status, board map
      fen.ts            normalize and validate FEN, map setup errors to our codes
      pgn.ts            PGN text to games with a FEN after every ply
      notation.ts       UCI to SAN, PV to SAN line, SAN to UCI
      attacks.ts        attackers and defenders per square, for either colour
      see.ts            static exchange evaluation on a square
      material.ts       material count and balance
    engine/
      uci-process.ts    one Stockfish subprocess: spawn, send, read lines, state machine
      uci-parser.ts     parse id, info, bestmove lines into typed records
      pool.ts           N processes, priority queue, acquire, release, stop
      analyze.ts        analyze(fen, opts) and the progressive-deepening generator
      probes.ts         null-move probes: threat before and after a move
      cache.ts          analysis cache keyed by fen, depth, multipv, engine version
      maia.ts           lc0 wrapper returning move probabilities (optional)
    facts/
      index.ts          buildEvidencePacket(position, analysis, playedMove?)
      hanging.ts        undefended and en-prise pieces
      tactics.ts        pins, forks, skewers, discovered attacks, trapped pieces
      threats.ts        threat summary from the null-move probe
      king-safety.ts    shield, open files, attackers in the king zone
      structure.ts      isolated, doubled, passed pawns, open files, bishop pair
      classify.ts       move classification and accuracy from win-probability drop
      motifs.ts         theme tags for a position or a mistake
    narrator/
      client.ts         llama-server manager and client: spawn, health, streaming, abort
      prompts.ts        versioned system and stage prompts
      levels.ts         style guides for beginner, intermediate, advanced
      claims.ts         claim taxonomy and one deterministic verifier per claim type
      verify.ts         claim check loop and prose post-check
      explain.ts        orchestrator: select claims, verify, write, post-check
    review/
      job.ts            game review runner with progress events
      accuracy.ts       per-move and per-game accuracy
    training/
      socratic.ts       guess scoring against MultiPV and human-like moves
      hints.ts          three-step hints that never reveal the move
      deck.ts           card creation from review mistakes
      sm2.ts            spaced-repetition scheduling
    importers/
      lichess.ts        fetch games for a user or one game by id
      chesscom.ts       fetch a user's monthly archive
    db/
      index.ts          open file, run migrations
      migrations/       001_init.sql and onward
      repos/            games, reviews, cards, cache, settings
  web/
    index.html, main.tsx, App.tsx
    api/                client.ts typed fetch wrapper, stream.ts SSE consumer
    state/              store.ts Zustand store, selectors.ts
    components/
      board/            Board, Piece, SquareLayer, Arrows, PromotionDialog, useBoardInput
      EvalBar, EvalGraph, PvLines, MoveList, NarrationPanel, FenInput,
      ImportDialog, LevelSelect, SocraticPanel, DeckPanel, HumanVsEngine,
      SettingsPanel, StatusBar
    pages/              AnalyzePage, ReviewPage, TrainPage, SettingsPage
    styles/             tokens.css, board.css, layout.css
    assets/pieces/      one SVG per piece and colour
  scripts/
    dev.ts              run server and bundler together
    doctor.ts           check Stockfish, llama-server, model file, lc0, database
    eval-narrator.ts    narration harness (fetch-models.ts and make-dataset.ts live here too)
  tests/
    unit/, integration/, fixtures/ (positions.json, pgn/, uci-logs/)
```

## Engine layer

The engine layer wraps Stockfish in a typed, pooled and cached API that returns lines, evaluations and threat probes for any legal FEN. Nothing outside `server/engine/` talks UCI.

**Process lifecycle (uci-process.ts)**

- Spawn Stockfish with piped stdin and stdout. Send `uci`, wait for `uciok`, read the `id name` line as the engine version.
- Set options once: Threads (default 1), Hash (default 64 MB), UCI\_ShowWDL true. Set MultiPV per search. Then send `isready` and wait for `readyok`.
- State machine: starting, idle, searching, stopping, dead. One search at a time per process.
- A search sends `position fen <fen>` then `go depth <n>` or `go movetime <ms>`. Send `ucinewgame` plus `isready` first when the request is flagged `fresh` (default true for imports, false when stepping through one game, so the hash table helps).
- `stop` always drains until the matching `bestmove` arrives, so the next search never reads stale output.
- Watchdog: no `bestmove` within the timeout (default 30 s) kills the process, respawns it and fails the request with `engine_timeout`.
- Crash: mark dead, reject in-flight work with `engine_crashed`, respawn with backoff of 1, 2 and 4 seconds, then give up and report `engine_unavailable`.
- Injection guard: the only strings written to stdin are a FEN re-serialized by chessops from a parsed position and UCI moves matching `^[a-h][1-8][a-h][1-8][qrbn]?$`. Raw user text never reaches the engine, so a newline in a pasted FEN cannot smuggle in a command.

**Parser (uci-parser.ts)**

`parseInfoLine` turns `info depth 18 seldepth 25 multipv 2 score cp 34 wdl 411 520 69 nodes 1200000 nps 900000 time 1300 pv e2e4 e7e5` into a typed InfoRecord: depth, seldepth, multipv index, score (cp or mate), bound flag (lowerbound or upperbound), wdl triple, nodes, nps, timeMs and the PV as UCI moves. It returns null for `info string`, `currmove` and malformed lines, never throws. UCI scores are relative to the side to move; the parser keeps them as given and `analyze` converts them to White's point of view once.

**Analysis (analyze.ts)**

- `analyze(fen, opts)` options: multipv 1 to 5 (default 3), depth up to 30 (default 18), optional movetime in ms, fresh, priority, AbortSignal.
- Order of work: terminal check, cache lookup, acquire an engine, search, keep the last non-bound InfoRecord per multipv index at the deepest depth, build the result.
- Checkmate and stalemate positions never reach the engine. Checkmate returns `terminal: "checkmate"` with the winner. Stalemate returns an eval of 0.
- Every score in AnalysisResult is from White's point of view, with a helper `forSide(color)` for the UI.
- `analyzeStream(fen, opts)` is an async generator. It yields a progress update for each completed depth from depth 6 on, throttled to 10 per second, then the final result. Aborting the signal sends `stop`.

**Win probability (shared/winprob.ts)**

When the engine supplies WDL, win percentage for White is (W + D / 2) / 10 with W and D in per-mille for White. Otherwise use the centipawn curve below. Mate scores map to 100 or 0. The result stores both so the UI can show either.

```latex
win\% = 50 + 50 \cdot \left( \frac{2}{1 + e^{-0.00368208 \cdot cp}} - 1 \right)
```

**Null-move probes (probes.ts)**

A probe passes the turn to learn what a position is threatening. Both probes validate the flipped FEN with chessops first and return `skipped` with a reason when it is illegal.

| Probe | Position searched | Skipped when | Answers |
| --- | --- | --- | --- |
| threatBefore | Current position with the side to move flipped and en passant cleared | The side to move is in check | What does the opponent threaten if I do nothing? |
| threatAfter | Position after a move, flipped back to the mover | The move gives check | What does my move threaten next? |

A threat counts as real when passing costs the side to move at least 10 win-percentage points against the engine's evaluation of the true position, or when the threat move captures material or mates. Probes search MultiPV 1 at depth 14 and are cached like any analysis.

**Cache (cache.ts)**

- Key: SHA-1 of the first four FEN fields (en passant kept only when a legal en passant capture exists), engine version and multipv.
- A hit needs cached depth at or above the requested depth and cached multipv at or above the requested multipv. Extra lines are sliced off.
- Rows store the result JSON and created\_at. Keep at most 200,000 rows and delete the oldest first.

**Pool (pool.ts)**

- Size: ENGINE\_POOL\_SIZE, default the smaller of 4 and cores minus 1, at least 1.
- Priorities: interactive (0), review (1), probe and prefetch (2). First-in first-out within a priority.
- Review jobs may use at most pool size minus 1 engines when the pool has more than one, so a click on the board never waits behind a review.
- `run(priority, task, signal)` acquires a free process, runs the task, and always releases it, including on abort and error.

**Public functions**

| Function | Inputs | Returns |
| --- | --- | --- |
| UciProcess.start | path, options | Promise resolved after `readyok` |
| UciProcess.search | fen, go parameters, onInfo callback, AbortSignal | Promise of the best move |
| UciProcess.stop | none | Promise resolved after `bestmove` |
| UciProcess.kill | none | Promise resolved when the process has exited |
| parseInfoLine | one stdout line | InfoRecord or null |
| EnginePool.run | priority, task, AbortSignal | the task's result |
| analyze | fen, AnalyzeOptions | AnalysisResult |
| analyzeStream | fen, AnalyzeOptions, AbortSignal | async generator of AnalysisProgress ending in AnalysisResult |
| nullMoveProbe | fen, kind, optional move | ProbeResult or Skipped |
| cache.get, cache.put | key, result | cached AnalysisResult or null, void |

Errors raised by this layer: `engine_unavailable`, `engine_timeout`, `engine_crashed`, `invalid_fen`, `aborted`.

## Chess core and fact extractor

The fact extractor turns a position, an analysis and an optional played move into an evidence packet of checked chess facts, using plain code that sits on a small chess core. No LLM touches this layer.

**Chess core (server/chess/)**

`Position` is an immutable wrapper over chessops. Every method returns plain data so handlers can serialize it directly.

| Member | Returns | Notes |
| --- | --- | --- |
| Position.fromFen(text) | Position or a typed FenError | Accepts a bare piece placement or missing counters; see the import section |
| fen() | canonical FEN string | Always re-serialized, never echoed from input |
| turn | white or black |  |
| legalMoves() | list of Move | Move: uci, san, from, to, promotion, captured, flags (capture, check, mate, castle, enPassant, promotion) |
| play(uci) | new Position | Throws `illegal_move` for any move not in legalMoves |
| status() | object | check, checkmate, stalemate, insufficientMaterial, fiftyMoveRule |
| board() | 64 cells, rank 8 first | Each cell null or {type, color}; the API turns it into the eight-string board of PositionView |
| pieces() | list | {square, type, color} for every piece |
| attackers(square, color) | squares | Pieces of that colour attacking the square, x-rays excluded |
| defenders(square) | squares | Own pieces that guard the occupant of the square |
| see(move) | integer | Static exchange evaluation in pawns for the capturing side, swap-list method, king as last capturer |
| material() | object | Counts per type and balance using 1, 3, 3, 5, 9 |

**Fact shape**

Every fact is `{id, type, side, squares, pieces, salience, data, text}`. The `id` is stable inside one packet (f1, f2, ...). The `text` is a short neutral sentence produced by code, for example "Black knight on e5 is attacked by the d4 pawn and has no defender". Salience is 0 to 100 and decides which facts the packet keeps (top 12 per side).

**Fact types**

| Type | Definition | Key data fields | Salience |
| --- | --- | --- | --- |
| hanging | A piece attacked by the opponent with no defender, or attacked where the exchange sequence (SEE) wins material for the attacker | square, piece, attackers, defenders, seeGain | 40 + 8 per pawn of value at stake |
| pin | A slider, a piece and a more valuable piece (or the king) on one line, so the middle piece is pinned; absolute when the target is the king | pinner, pinned, target, absolute | 55 absolute, 35 relative |
| fork | A legal move after which one piece attacks two or more targets that are the king, undefended, or worth more than the forker, and the forker is safe by SEE | move, forker, targets | 70 |
| skewer | A slider attacks a valuable piece with a lesser or undefended piece behind it on the same line | attacker, front, back | 50 |
| discovered | A move by a piece that opens a friendly slider's line onto an enemy piece or king | mover, slider, target, isCheck | 60 |
| trapped | A non-pawn piece that is attacked and every square it can reach loses material by SEE | square, piece, escapes | 55 |
| mate\_threat | The side to move can mate in 1, or the opponent threatens mate in 1 (from the probe) | move, mateIn | 100 |
| only\_move | Best line beats the second line by at least 15 win-percentage points | best, secondBest, gap | 65 |
| material | Material balance and notable imbalance (exchange up, bishop pair, extra pawn) | balance, imbalance | 30 |
| king\_safety | Shield pawns in front of the king, open or half-open files near it, enemy attackers in the king zone (adjacent squares plus three in front) | shield, openFiles, attackers, castled | 20 to 60 by attacker count |
| pawn\_structure | Isolated, doubled, passed and protected-passed pawns, pawn islands | type, squares | passed 45, others 20 |
| activity | Rook on an open or semi-open file, rook on the 7th, knight outpost (rank 4 to 6, pawn-supported, no enemy pawn can attack it) | piece, square, kind | 25 |
| development | Minor pieces still on starting squares and centre pawns, only while the move number is 12 or lower | undeveloped, centre | 25 |
| passed\_race | Endgames without queens: distance of each king and each passed pawn to the promotion square | pawn, distance, kingDistances | 50 |

**Move facts (when a move is given)**

| Field | Meaning |
| --- | --- |
| flags | capture, check, mate, castle, enPassant, promotion, and the captured piece |
| seeAtDestination | SEE of the destination square after the move; negative means the moved piece is lost |
| leavesHanging | Own pieces that are hanging after the move but were not before |
| defends | Own pieces that were attacked and are safe after the move |
| discoversAttack | Discovered facts created by the move |
| parriesThreat | True when the pre-move threat (from threatBefore) no longer wins material or mates after the move |
| createsThreat | The follow-up from threatAfter, when real |
| refutation | The engine's best reply and PV when the move loses at least 5 win-percentage points |
| materialAlongPv | Material balance after each ply of the PV, so a sacrifice shows as a dip followed by recovery or mate |

**Evidence packet (facts/index.ts)**

`buildEvidencePacket(position, analysis, playedMove?, probes?, humanlike?)` returns one JSON object with these sections.

| Section | Contents |
| --- | --- |
| position | fen, side to move, move number, phase (opening, middlegame, endgame), and every piece by colour in SAN-style form (Kg1, Qd1, ...) |
| eval | best eval from White's side, win percentage, mate distance if any |
| lines | Up to 5 candidates: rank, first move SAN, eval, win percentage, PV in SAN (8 plies), material after each ply |
| playedMove | SAN, its rank among the lines or "outside top N", win percentage before and after, loss, classification, refutation PV |
| facts | The top facts for each side, each with id, type, data and text |
| threats | threatBefore and threatAfter results, or skipped with the reason |
| humanlike | Rating and top human moves with probabilities when Maia is on |
| meta | evidenceVersion, engine version, depth, multipv, generated-at |

The packet is deterministic for the same FEN, move and settings. Test fixtures store golden packets so any extractor change shows up as a diff.

**Public functions**

| Function | Returns |
| --- | --- |
| computeFacts(position) | Fact list for both sides |
| computeMoveFacts(position, move, probes) | Move fact object |
| rankFacts(facts, limit) | Top facts by salience |
| buildEvidencePacket(...) | EvidencePacket |
| renderPieceList(position) | Plain-language piece list used in the packet |

## Narration layer

The narrator turns verified facts into prose with a small local model: code picks and verifies typed claims, the model writes only about those claims, and code checks the prose again. The model runs on the user's machine from installed GGUF weights, so nothing leaves the computer.

&#91;embedded content: narration pipeline · 1 model call, 3 code steps, 1 retry loop\]

Code selects and verifies the claims before the model writes and checks the prose after, so the model never writes about a claim that code has not confirmed.

**Stages**

1. **Select (stage A).** Code ranks the facts in the evidence packet by salience for the question type and keeps up to 6 as typed claims. An optional mode lets the model choose among fact ids through grammar-constrained output, never free text; the harness decides whether it helps (v1.1).
2. **Verify.** Code checks every claim independently from the position. It does not trust the fact list the claims came from. Failed claims are dropped and logged.
3. **Write (stage B).** The local model gets a compact brief (verified claims, the top lines in SAN, up to three fact sentences and the level style guide) instead of the whole packet, and streams the explanation plus one takeaway sentence.
4. **Post-check (stage C).** Code scans the prose for SAN moves, square names and piece-on-square phrases. Each must exist in the evidence or in a verified claim. Up to two regenerations are allowed, each listing the offending phrases and using a lower temperature. Sentences that still fail are removed, or marked "unverified" when removal breaks the text. If every attempt fails, the response falls back to hybrid text.

**Question types**

| Type | Trigger | What the explanation must cover |
| --- | --- | --- |
| why\_best | User clicks "Explain" on a position | Why the top line works and what the main alternative misses |
| why\_mistake | Played move lost 5 or more win-percentage points | What the move allowed, the refutation, what to play instead |
| why\_good | Played move is the top line or within 2 points | The idea behind it and the threat it stops or creates |
| threat | User toggles "what is threatened" | The opponent's threat from threatBefore and how to meet it |
| compare | User picks two moves | The difference in outcome with one line for each |
| human\_vs\_engine | Maia is on and the top human move differs from the engine's | Why the human move is natural and what it overlooks |
| follow\_up | User types a question about the position | Answer only from evidence or from one extra analysis the system runs |

**Claim taxonomy (narrator/claims.ts)**

Each claim has a type, parameters and a position reference `at`: `root`, `after_played`, or a line id with a ply (for example `L1@3`). Each type has one deterministic verifier and declares the squares and arrows the UI highlights.

| Claim type | Parameters | Verifier checks |
| --- | --- | --- |
| best\_move | move | Equals the first move of line 1 |
| hangs | square, color, at | That piece is hanging or loses by SEE in the referenced position |
| attacks | from, to, at | The piece on `from` attacks `to` |
| defends | from, to, at | The piece on `from` guards the piece on `to` |
| pins | pinner, pinned, target, at | The pin exists, absolute or relative |
| forks | move, targets | The fork rule from the fact table holds after the move |
| trapped | square, at | The trapped rule holds |
| gives\_check | move, at | The move is legal and gives check |
| is\_mate | line, plies | Replaying the PV ends in checkmate at that ply |
| wins\_material | line, ply, amount, side | Material along the PV changes by at least that amount for that side |
| threatens | move | Equals a real threatBefore or threatAfter move |
| refutes | played, reply | Reply is the engine's first refutation move |
| eval\_swing | before, after | Both win percentages match the packet within 2 points |
| passed\_pawn | square, at | The pawn is passed |
| principle | text | Not checkable. Allowed once per explanation, shown with a "principle" badge, never as a verified claim |

**Prompt contract (narrator/prompts.ts, version narrator.v1)**

- Use only the evidence packet and verified claims. Do not state an evaluation, a move or a square that is not in them.
- Write moves in SAN exactly as the packet gives them. Name the piece and square the first time ("the knight on f6").
- One main idea per explanation. Lead with the answer, then the reason, then the line.
- When the played move and the best move differ, say what the played move missed before saying what the best move does.
- When the evidence holds no concrete tactic, say the difference is positional and name the facts that show it. Never invent a tactic.
- Address the learner as "you". No emoji, no scolding, no filler praise.
- Stage B never adds claims. Keep the prompt short: a fixed system prompt and two worked examples per level, kept as a cached prefix, then the brief.

**Level style guides (narrator/levels.ts)**

| Level | Length | Vocabulary | Lines shown |
| --- | --- | --- | --- |
| beginner | 90 words or fewer | Piece names only; defines fork, pin and check on first use | 1 line, up to 4 plies |
| intermediate | 150 words or fewer | Tactical and positional terms without definitions | up to 2 lines |
| advanced | 220 words or fewer | Structure, plans and evaluation numbers allowed | up to 3 lines |

**Streaming protocol**

`POST /api/explain` returns server-sent events in this order: `evidence` (summary of the packet), `claims` (each claim with status verified or dropped), `token` (text deltas from stage B), `postcheck` (ok, or the flagged sentences), `done`. While the model server starts, a status event with state loading\_model comes first. The UI shows verified claims as chips under the text. Hovering a chip draws its squares and arrows on the board.

**Failure behaviour**

- If the model file is missing, the server cannot start, or NARRATOR\_MODE is template, `renderTemplateNarration(packet, level)` writes a deterministic explanation from the top facts and lines. The response sets `mode: "template"` and the UI shows a small badge.
- A generation that runs past 45 s, or a server error, retries once, then falls back to hybrid text and then to template text.
- Narrations are cached by SHA-1 of the canonical packet JSON, level, question type, model file hash, mode and prompt version.

**Model settings**

| Setting | Default | Purpose |
| --- | --- | --- |
| NARRATOR\_MODE | model | model, hybrid or template; see the local model runtime section |
| NARRATOR\_MODEL\_PATH | ./models/narrator.gguf | GGUF weights; the file is chosen by the M4 harness run |
| NARRATOR\_MAX\_TOKENS | 220 | Keeps explanations short and fast |
| NARRATOR\_TEMPERATURE | 0.3 | Lower on retries to reduce invented details |

**Public functions**

| Function | Returns |
| --- | --- |
| explain(packet, request, signal) | Async generator of NarrationEvent |
| selectClaims(packet, request) | Claim list ranked by code |
| verifyClaims(claims, context) | Each claim with status and highlight squares |
| writeProse(brief, level) | Async stream of text deltas |
| postCheck(text, packet, verifiedClaims) | ok flag and flagged sentences |
| renderTemplateNarration(packet, level) | Deterministic text |

## Local model runtime

The narrator runs a small open-weight model on the user's own machine through llama.cpp's server, which the app starts as a child process the same way it starts Stockfish. After the weights are installed, no position, game or explanation leaves the computer.

**Runtime choice**

- `llama-server` from llama.cpp serves a GGUF file over an OpenAI-compatible HTTP API on localhost. [Google's Gemma guide for llama.cpp](https://ai.google.dev/gemma/docs/integrations/llamacpp) shows this for Gemma 4, and the [LFM2 1.2B GGUF page](https://huggingface.co/LiquidAI/LFM2-1.2B-GGUF) shows the same for LFM2.
- A subprocess matches the Stockfish and lc0 pattern, isolates crashes, needs no native bindings in Bun, and loads the weights once.
- `narrator/llama-server.ts` exposes one function, `generate(prompt, options, signal)`. Ollama can sit behind the same function as a fallback runtime. In-process bindings are not planned because their Bun support is unverified.

**Candidate models**

This table lists candidates to compare, not a verdict. No speed or quality figure in this spec is measured yet.

| Model | Size class | Role in the plan |
| --- | --- | --- |
| [LFM2.5 350M](https://www.liquid.ai/lfm) | 350M parameters | Smallest option, with GGUF for llama.cpp at release. Probably too weak to write alone, so a hybrid-mode candidate |
| [LFM2 1.2B](https://huggingface.co/LiquidAI/LFM2-1.2B-GGUF) | 1.2B parameters | Official GGUF including a Q4\_K\_M build. First candidate for model mode |
| [LFM2.5 2.6B](https://huggingface.co/lmstudio-community/LFM2.5-2.6B-GGUF) | 2.6B parameters | Larger LFM candidate with Q4\_K\_M GGUF builds |
| [Gemma 4 E2B](https://ai.google.dev/gemma/docs/integrations/llamacpp) | Small on-device Gemma 4 variant | GGUF from ggml-org, served by llama-server |
| [Gemma 4 E4B](https://dev.to/linnn_charm_2e397112f3b51/gemma-4-complete-guide-architecture-models-and-deployment-in-2026-3m5b) | Next size up | Reported available as pre-quantized GGUF; the step up if E2B is too weak |
| [Gemma 4 12B](https://developers.googleblog.com/en/bringing-gemma-4-12b-to-your-laptop-unlocking-local-agentic-workflows-with-google-ai-edge/) | 12B parameters | Google positions it for laptops; press coverage says 16 GB of RAM. Use only if smaller models fail, or as a teacher for fine-tuning data |

In M4 the harness runs every candidate file. The default is the smallest file that meets the narration targets in model mode. If none does, hybrid mode ships as the default and the tuned model from M10 becomes the goal.

**Installation and packaging**

1. `bun run models:fetch` reads `models/manifest.json`, downloads the listed GGUF file from Hugging Face, checks its pinned SHA-256, resumes partial downloads and writes the file into `models/`. It needs the network once, at install time.
2. `llama-server` comes from a package manager or a llama.cpp release download, and `LLAMA_SERVER_PATH` overrides the lookup. Doctor requires a recent build, because new architectures need current llama.cpp; one [Gemma 4 deployment guide](https://dev.to/linnn_charm_2e397112f3b51/gemma-4-complete-guide-architecture-models-and-deployment-in-2026-3m5b) notes a tokenizer fix that landed after launch. M4 confirms the minimum release.
3. A release archive may bundle the binary and the weights for a true install-and-run experience, but only if the licence allows redistribution. LFM2 ships under the [LFM Open License v1.0](https://lmstudio.ai/models/lfm2) and Gemma has its own terms. Read both before bundling; fetch-on-install avoids redistributing at all.
4. Each `manifest.json` entry holds name, file, sha256, sizeBytes, quantization, license, minLlamaCpp and promptVersion.

**Server management (narrator/llama-server.ts)**

- Start with `llama-server -m <file> --host 127.0.0.1 --port <free port> --ctx-size 4096 --threads <n> --parallel 1`, adding `--n-gpu-layers` when NARRATOR\_GPU\_LAYERS is set. Poll `GET /health` until it reports ready, with a 120 s timeout, and record the load time.
- Start lazily by default. The first explain request starts the server and the stream sends a `status` event with state `loading_model`. NARRATOR\_PRELOAD=true starts it at boot. The app stops the server after NARRATOR\_IDLE\_MINUTES without a request.
- Generate through `POST /v1/chat/completions` with streaming on. The fixed system prompt and worked examples form a constant prefix, so the server's prompt cache processes them once. Closing the request stops generation.
- The port is ephemeral and bound to 127.0.0.1 only.
- Before starting, compare free RAM with the file size (heuristic: file size times 1.3, tuned in M4). Too little memory means template mode with a plain message instead of a swap storm.
- Crash: respawn once. A second failure puts the session in template mode and the status bar says so.

**Designing for a small model**

- Send a compact brief, not the packet. `renderBrief(packet, claims, level)` produces plain text: up to 3 lines in SAN, the verified claims, up to 3 fact sentences and the level rule. The target is a few hundred tokens.
- Keep two worked examples per level in the cached prefix, written by hand and checked by the post-check.
- llama-server accepts a grammar or JSON schema that constrains decoding. Use it for the optional model-assisted claim selection and for sorting a follow-up question into a question type. M4 confirms the exact request fields.
- The post-check is stricter than it would be for a large model: up to two regenerations at lower temperature, then hybrid text.

**Narrator modes (NARRATOR\_MODE)**

| Mode | Facts are written by | Prose is written by | Use when |
| --- | --- | --- | --- |
| model | The model, from the brief | The model | The chosen model passes the harness |
| hybrid | Code templates, one sentence per verified claim | The model writes a lead-in and a takeaway, 40 words in total | The model is weak at factual prose |
| template | Code | Code | No model file, a server failure, or the learner chose it |

Trust runs from template (highest) to model (lowest). A response may fall from model to hybrid to template within one request, and the `done` event reports the mode that produced the text.

**Targets to measure in M4**

- First token under 2 seconds with a warm server.
- A 120-token explanation under 10 seconds on a laptop CPU with the chosen file.
- Cold load under 30 seconds.
- The harness records tokens per second and peak memory per machine, so the targets can be tuned to real hardware.

**Narrator settings**

| Variable | Default | Meaning |
| --- | --- | --- |
| NARRATOR\_CTX | 4096 | Context size passed to llama-server |
| NARRATOR\_THREADS | auto | Physical core count |
| NARRATOR\_GPU\_LAYERS | 0 | Layers to offload to a GPU; 0 keeps everything on the CPU |
| NARRATOR\_PRELOAD | false | Start the server at boot instead of on first use |
| NARRATOR\_MAX\_TOKENS | 220 | Output cap per explanation |
| NARRATOR\_TEMPERATURE | 0.3 | Lowered further on retries |
| NARRATOR\_PORT | auto | Pick a free local port |

**Public functions**

| Function | Returns |
| --- | --- |
| LlamaServer.ensureReady(signal) | Promise resolved when `/health` is ready |
| LlamaServer.stop() | Promise resolved when the process has exited |
| generate(prompt, options, signal) | Async stream of text deltas |
| renderBrief(packet, claims, level) | Compact prompt text |
| renderHybridNarration(claims, level) | Template sentences for the verified claims |
| checkModelFile(manifestEntry) | Hash and size result |

**Fine-tuning path (M10, optional)**

A base model may write adequate coaching with a good prompt. If it does not, the project already produces everything needed to train a narrator.

1. `scripts/make-dataset.ts` samples positions and played moves from imported games, builds briefs, and asks a teacher model to write the explanation. The teacher can be a larger local model. If it is a hosted model, confirm its terms allow using outputs for training.
2. Keep an example only when every claim verifies and the post-check flags nothing. This is verified distillation: the engine and the verifiers decide which teacher outputs are true, not the teacher.
3. Split by game, not by position, so test positions never share a game with training data. Hold out the 200 harness positions.
4. Fine-tune the smallest candidate that passed hybrid but failed model mode, using LoRA on a GPU machine or a hosted notebook. [Liquid's model table](https://docs.liquid.ai/lfm/key-concepts/models) marks which LFM checkpoints are trainable. The training format must match the chat template that llama-server applies.
5. Merge the adapter, convert to GGUF with llama.cpp's conversion script, quantize to Q4\_K\_M, add the file to `models/manifest.json` and bump `promptVersion`.
6. Run the harness on the tuned file. Ship it only if claim precision and post-check pass rate beat the base model.

## Learning modes

Four learning modes sit on top of the engine and the narrator: move classification, Socratic guessing, human-versus-engine comparison and a blunder deck. Each one reuses the same analysis and evidence packet.

**Move classification (facts/classify.ts)**

Loss is the mover's win percentage after the best line minus the mover's win percentage after the played move, in percentage points. Defaults equal Lichess's winning-chance deltas of 0.1, 0.2 and 0.3, which are 5, 10 and 15 points, and live in shared/constants.ts.

| Label | Rule | Glyph |
| --- | --- | --- |
| Best | Played move is line 1, or loss is 0.5 or less | none |
| Good | Loss under 5 | none |
| Inaccuracy | Loss 5 to under 10 | ?! |
| Mistake | Loss 10 to under 15 | ? |
| Blunder | Loss 15 or more | ?? |
| Only move | Played move is line 1 and line 2 is 15 or more points worse | ! |

Extra flags: `missed_mate` when the best line is a forced mate for the mover and the played line is not. Per-move accuracy uses the formula below with loss in points, clamped to 0 to 100. Game accuracy per side is the mean of its move accuracies.

```latex
accuracy = 103.1668 \cdot e^{-0.04354 \cdot loss} - 3.1669
```

A review analyses each position once at depth 16 with MultiPV 3. The position after ply i is also the position before ply i+1, so a game of N plies needs N+1 analyses.

**Mistake themes (facts/motifs.ts)**

| Tag | Rule |
| --- | --- |
| ignored\_threat | Loss of 10 or more and the move does not parry the threatBefore move |
| hung\_piece | Loss of 10 or more and leavesHanging is not empty |
| missed\_tactic | Line 1 starts a fork, skewer, discovered attack or mate threat and the played move does not |
| missed\_mate | The missed\_mate flag is set |
| allowed\_tactic | The refutation is a fork, skewer, discovered attack or mate |
| king\_exposed | Loss of 10 or more and 3 or more enemy attackers in the king zone after the move |
| endgame\_technique | Endgame phase, loss of 10 or more, none of the tags above |
| positional | Loss of 10 or more and no other tag matched |

**Socratic mode (training/socratic.ts, hints.ts)**

1. The server picks a position from the current board, from a review mistake, or from a due card, and keeps the engine answer hidden.
2. The learner moves a piece on the board. The server analyses with MultiPV 5 at depth 18 and scores the guess: rank among the lines (or "outside the top 5"), loss in points, classification.
3. The reveal shows the best line and calls the narrator with `why_best` when the guess was best or within 2 points, otherwise `why_mistake` with the guess as the played move.

Hints are written by code, never by the LLM, so they cannot leak the move by accident or hallucinate. Each hint lowers the score cap.

| Hint | Content | Score cap |
| --- | --- | --- |
| 1 | The theme in words: "something of yours is hanging", "look for a check", "your opponent threatens mate" | 90 |
| 2 | The square of the piece to move, highlighted on the board | 70 |
| 3 | The destination file or rank, not the square | 50 |

Socratic score is the move accuracy from the formula above, rounded, capped by the hints used. Accepted answers are line 1 and any line within 2 points of it.

**Human versus engine (engine/maia.ts)**

- Run lc0 as a second subprocess with a Maia weights file for a chosen rating (the Maia family covers 1100 to 1900). Search with `go nodes 1` so the result is the network's raw move preference, and read the per-move policy values from lc0's verbose move output. Verify the exact option name in the M7 spike.
- The result is the top 5 human moves with probabilities for that rating.
- Two teaching flags: `hard_to_find` when the engine's best move has under 10 percent probability at that rating, and `popular_mistake` when the most likely human move loses 10 or more points.
- The app works without lc0. `/api/health` reports `maia.available` and the UI hides the panel when it is false.

**Blunder deck (training/deck.ts, sm2.ts)**

- Card source: every mistake or blunder by the learner's side in a review. The learner's colour is chosen at import; with no colour set, cards come from both sides.
- A card stores the FEN before the move, the best move, the accepted answers, the move actually played, theme tags, and the game and ply. Cards are deduplicated by normalized FEN.
- Grading: a move in the accepted set is correct. Quality is 1 for a wrong move, 3 for correct with a hint, 4 for correct, 5 for correct in under 5 seconds.
- Scheduling is SM-2. Ease factor starts at 2.5 and never drops below 1.3. After quality q the ease changes by 0.1 − (5 − q) × (0.08 + (5 − q) × 0.02). Repetition 1 gives 1 day, repetition 2 gives 6 days, then the interval is multiplied by ease. A quality under 3 resets repetitions to 0, sets the interval to 1 day and adds a lapse.
- Due list: due\_at at or before now, oldest first, at most 20 new cards a day.
- Theme dashboard on the Train page: mistakes by tag and by phase, with the most frequent tag shown as "your recurring pattern".

**Public functions**

| Function | Returns |
| --- | --- |
| classifyMove(before, after, played) | label, loss, accuracy, flags |
| tagMistake(moveFacts, packet) | list of theme tags |
| startSocratic(source) | position handle without the answer |
| scoreGuess(handle, uci) | rank, loss, classification, score |
| nextHint(handle) | hint level, text, highlight |
| humanMoves(fen, rating) | top human moves with probabilities and flags |
| cardsFromReview(reviewId, side) | created card ids |
| gradeCard(cardId, uci, ms, hintsUsed) | correctness, new schedule |
| dueCards(limit) | list of cards |

## HTTP API

The backend exposes a JSON REST API plus server-sent events (SSE) on `http://127.0.0.1:3000`, and the frontend is a thin client of it. The server computes every position fact, so the browser never needs its own rules engine.

**Conventions**

- Bodies are JSON in UTF-8, validated by the zod schemas in `shared/schemas.ts`. A failed validation returns `bad_request` with the field errors in `details`.
- Squares are lowercase (`e4`). Colours are `w` and `b`. Moves travel as UCI (`e2e4`, `e7e8q`) and are always returned with their SAN.
- All evaluations are from White's point of view: `cp` (centipawns), `mate` (signed moves to mate), `winPct` (0 to 100 for White).
- FEN strings in responses are canonical, re-serialized by the server.
- SSE responses use `Content-Type: text/event-stream`, one JSON object per `data:` line, a comment heartbeat every 15 s, and cancel the engine search when the client disconnects.
- Limits: request body 1 MB, PGN 1 MB, 50 games per import, one explain stream per client at a time, the model server stops after `NARRATOR_IDLE_MINUTES` minutes (default 30) without a request.
- Every response carries an `x-request-id` header that also appears in server logs.

**Endpoints**

| Method and path | Purpose | Request | Response |
| --- | --- | --- | --- |
| GET /api/health | Engine, narrator, Maia and database status | none | Health |
| GET /api/settings | Read settings | none | Settings |
| PUT /api/settings | Update settings | partial Settings | Settings |
| POST /api/position | Strict position view, optionally after a move list | fen, moves? | PositionView |
| POST /api/import/fen | Tolerant FEN parser with warnings | input | PositionView, warnings |
| POST /api/import/pgn | Store games from PGN text | pgn, side? | GameSummary list |
| POST /api/import/lichess | Fetch and store games for a username | username, max?, since?, side? | GameSummary list |
| POST /api/import/chesscom | Fetch one monthly archive | username, year, month, side? | GameSummary list |
| GET /api/games | List stored games | limit, offset | GameSummary list |
| GET /api/games/:id | One game with a FEN per ply | none | Game |
| DELETE /api/games/:id | Remove a game and its reviews | none | ok |
| POST /api/analyze | Engine lines for a FEN | fen, multipv?, depth?, movetime?, facts?, probes? | AnalysisResult |
| GET /api/analyze/stream | Progressive deepening as SSE | fen, multipv?, depth? (query) | events progress, done |
| POST /api/evidence | The evidence packet, for inspection | fen, move?, multipv?, depth? | EvidencePacket |
| POST /api/explain | Narrated explanation as SSE | ExplainRequest | events evidence, claims, token, postcheck, done |
| POST /api/reviews | Start a game review | gameId or pgn, depth?, multipv?, side? | 202 with reviewId |
| GET /api/reviews/:id | Review state and results | none | Review |
| GET /api/reviews/:id/events | Live review progress as SSE | none | events progress, move, done |
| POST /api/reviews/:id/cancel | Stop a running review | none | ok |
| POST /api/reviews/:id/explain | Explain one ply from stored analysis | ply, level | same SSE as /api/explain |
| GET /api/humanlike | Human-like move probabilities | fen, rating (query) | HumanLike |
| POST /api/socratic/start | Begin a guess round | source, fen?, reviewId? | handle and PositionView |
| POST /api/socratic/hint | Next hint | handleId | level, text, highlight |
| POST /api/socratic/guess | Score a guess | handleId, move | GuessResult |
| POST /api/deck/from-review | Create cards from a review's mistakes | reviewId, side? | created, skipped |
| GET /api/deck/due | Cards due now, answers withheld | limit (query) | Card list |
| POST /api/deck/:id/grade | Grade a card answer | move, ms, hintsUsed | correct, answer, schedule |
| GET /api/deck/stats | Counts by tag and phase | none | DeckStats |

**PositionView**

The representation the frontend renders. `board` is eight rank strings from rank 8 to rank 1 using FEN piece letters and `.` for empty squares.

```json
{
  "fen": "rnbqkbnr/pppppppp/8/8/4P3/8/PPPP1PPP/RNBQKBNR b KQkq - 0 1",
  "turn": "b",
  "moveNumber": 1,
  "board": ["rnbqkbnr", "pppppppp", "........", "........", "....P...", "........", "PPPP.PPP", "RNBQKBNR"],
  "pieces": [{ "sq": "e4", "type": "p", "color": "w" }],
  "legalMoves": [{ "uci": "e7e5", "san": "e5", "from": "e7", "to": "e5", "flags": [] }],
  "status": { "check": false, "checkmate": false, "stalemate": false, "insufficientMaterial": false, "fiftyMove": false },
  "material": { "white": 39, "black": 39, "balance": 0 },
  "lastMove": { "uci": "e2e4", "san": "e4" },
  "history": [{ "uci": "e2e4", "san": "e4", "fen": "rnbqkbnr/pppppppp/8/8/4P3/8/PPPP1PPP/RNBQKBNR b KQkq - 0 1" }]
}
```

`pieces` and `legalMoves` are shortened above. `lastMove` and `history` appear only when `moves` was sent.

**AnalysisResult**

```json
{
  "fen": "...", "depth": 18, "multipv": 3, "engine": "Stockfish 17", "terminal": null,
  "lines": [
    { "rank": 1, "uci": "g1f3", "san": "Nf3", "cp": 28, "mate": null, "winPct": 52.6,
      "wdl": [190, 760, 50], "depth": 18, "pvUci": ["g1f3", "d7d5"], "pvSan": ["Nf3", "d5"] }
  ],
  "evidence": null
}
```

With `facts: true` the `evidence` field holds the EvidencePacket. With `probes: true` it includes threatBefore and threatAfter.

**ExplainRequest**

| Field | Type | Notes |
| --- | --- | --- |
| fen | string | Position before the move, or the position to explain |
| type | why\_best, why\_mistake, why\_good, threat, compare, human\_vs\_engine, follow\_up | The question type |
| move | UCI, optional | The played or guessed move |
| moves | two UCI moves, optional | For compare |
| level | beginner, intermediate, advanced | Style guide |
| question | string up to 300 characters, optional | For follow\_up |
| rating | 1100 to 1900, optional | For human\_vs\_engine |
| multipv, depth | numbers, optional | Defaults from settings |

**Explain stream example**

```text
event: evidence
data: {"lines": 3, "facts": 7, "threats": {"before": "Qxh7#"}}

event: claims
data: {"claims": [{"id": "c1", "type": "hangs", "status": "verified", "squares": ["h7"], "arrows": []}]}

event: token
data: {"text": "Your pawn on h7 is the target. "}

event: postcheck
data: {"ok": true, "flagged": []}

event: done
data: {"mode": "llm", "cached": false}
```

**Errors**

Every error has the shape `{"error": {"code": "...", "message": "...", "details": {}}}`.

| Code | HTTP | Meaning |
| --- | --- | --- |
| bad\_request | 400 | Schema validation failed |
| payload\_too\_large | 413 | Body over the limit |
| invalid\_fen | 422 | FEN rejected, `details.reason` names the rule |
| invalid\_pgn | 422 | PGN could not be parsed, `details.line` when known |
| illegal\_move | 422 | Move not legal in the position |
| not\_found | 404 | Unknown game, review, card or handle |
| rate\_limited | 429 | Request flood |
| engine\_unavailable | 503 | Stockfish missing or failed to start |
| engine\_crashed | 502 | Process died during the request |
| engine\_timeout | 504 | No best move within the timeout |
| upstream\_error | 502 | Lichess or chess.com request failed |
| narrator\_unavailable | 503 | Returned only to non-streaming callers; streams fall back to template mode |
| aborted | 499 | Client closed the request |
| internal | 500 | Unexpected error, logged with the request id |

## Shared types and data model

All domain and API types live in `shared/types.ts` with matching zod schemas in `shared/schemas.ts`, and one SQLite file (`bun:sqlite`) stores everything that must survive a restart. The tables below are the contract both sides code against.

**Enumerations (shared/types.ts)**

| Name | Values |
| --- | --- |
| Color | w, b |
| PieceType | p, n, b, r, q, k |
| Level | beginner, intermediate, advanced |
| QuestionType | why\_best, why\_mistake, why\_good, threat, compare, human\_vs\_engine, follow\_up |
| Classification | best, good, inaccuracy, mistake, blunder, only\_move |
| Phase | opening, middlegame, endgame |
| FactType | hanging, pin, fork, skewer, discovered, trapped, mate\_threat, only\_move, material, king\_safety, pawn\_structure, activity, development, passed\_race |
| ClaimType | best\_move, hangs, attacks, defends, pins, forks, trapped, gives\_check, is\_mate, wins\_material, threatens, refutes, eval\_swing, passed\_pawn, principle |
| ThemeTag | ignored\_threat, hung\_piece, missed\_tactic, missed\_mate, allowed\_tactic, king\_exposed, endgame\_technique, positional |

**Core types**

| Type | Fields |
| --- | --- |
| Move | uci, san, from, to, promotion?, captured?, flags (capture, check, mate, castle, enPassant, promotion) |
| Score | cp (integer or null), mate (signed integer or null), winPct (0 to 100, White), wdl? (W, D, L per mille, White) |
| Line | rank, move (Move), score (Score), depth, pvUci, pvSan |
| AnalysisResult | fen, depth, multipv, engine, terminal (null, checkmate or stalemate), lines (Line list), evidence? (EvidencePacket) |
| AnalysisProgress | depth, lines (Line list), nps, elapsedMs |
| ProbeResult | kind (before or after), skipped? (reason), threatMove?, pvSan?, swingPct?, real |
| Fact | id, type, side, squares, pieces, salience, data, text |
| EvidencePacket | position, eval, lines, playedMove?, facts, threats, humanlike?, meta (see the fact extractor section) |
| Claim | id, type, params, at, status (verified, dropped, principle), reason?, squares, arrows |
| NarrationEvent | event name (evidence, claims, token, postcheck, done) plus payload |
| HumanLike | rating, moves (uci, san, prob), flags (hard\_to\_find, popular\_mistake) |
| GuessResult | rank (or null), loss, classification, score, hintsUsed, lines, bestMove, explainRequest |
| GameSummary | id, source, white, black, result, whiteElo?, blackElo?, playedAt?, plyCount, side? |
| Game | GameSummary plus plies (ply, uci, san, fenBefore, fenAfter) and headers |
| ReviewSummary | id, gameId, status, progress (done, total), accuracy (white, black), counts per classification |
| ReviewPly | ply, color, move, winBefore, winAfter, loss, classification, flags, bestMove, tags |
| Card | id, fen, tags, phase, gameId?, ply?, dueAt, state (new, learning, review) |
| Settings | see below |
| Health | ok, engine (name, version, poolSize, busy), narrator (mode, modelFile, state), maia (available, ratings), db (ok) |

**Settings**

| Key | Default | Notes |
| --- | --- | --- |
| defaultLevel | intermediate | Narration level |
| depth | 18 | Interactive analysis depth, 8 to 30 |
| multipv | 3 | Candidate lines, 1 to 5 |
| reviewDepth | 16 | Depth for game reviews, 10 to 24 |
| narratorMode | model | model, hybrid or template; template needs no model file |
| humanRating | 1500 | Maia rating, 1100 to 1900 in steps of 200 |
| showThreats | false | Draw the null-move threat arrow |
| orientation | auto | auto follows the side to move; w or b fixed |
| theme | system | light, dark or system |

**SQLite tables (server/db/migrations/001\_init.sql)**

| Table | Columns | Notes |
| --- | --- | --- |
| meta | key (primary), value | Holds schema\_version |
| settings | key (primary), value\_json | One row per setting |
| analysis\_cache | key (primary), fen, engine, depth, multipv, result\_json, created\_at | Index on created\_at; pruned to 200,000 rows |
| narration\_cache | key (primary), fen, question\_type, level, model, prompt\_version, payload\_json, created\_at | Key is the SHA-1 described in the narration section |
| games | id (primary), source, source\_id, white, black, result, white\_elo, black\_elo, played\_at, side, pgn, imported\_at | Unique on (source, source\_id) |
| reviews | id (primary), game\_id (references games, cascade delete), status, depth, multipv, progress\_done, progress\_total, accuracy\_white, accuracy\_black, error, created\_at, finished\_at | Status: queued, running, done, failed, cancelled |
| review\_plies | review\_id (references reviews, cascade delete), ply, color, fen\_before, fen\_after, uci, san, win\_before, win\_after, loss, classification, flags\_json, best\_uci, analysis\_json, tags\_json | Primary key (review\_id, ply) |
| cards | id (primary), fen (unique, normalized), best\_uci, accepted\_json, played\_uci, tags\_json, phase, game\_id, ply, created\_at, due\_at, interval\_days, ease, reps, lapses, last\_quality | New cards start with ease 2.5 and reps 0 |
| card\_log | id (primary), card\_id (references cards, cascade delete), graded\_at, move, correct, quality, ms, hints\_used | One row per answer |

Socratic handles are held in memory with a 30-minute time to live and are not stored, because they only hold a FEN and the hidden analysis. Migrations run on startup in numeric order inside a transaction, and the database file never changes without a version bump in `meta`.

## Frontend

The frontend is a React single-page app with four pages that render from one Zustand store and ask the backend for every chess fact. It has no rules engine of its own: legal moves, board state and status all arrive in PositionView.

**Serving and routing**

- `server/index.ts` imports `web/index.html` as a Bun HTML import and mounts it at `/`, so `bun run dev` bundles TSX and CSS on the fly with hot reload. Everything under `/api` goes to the handlers.
- Client routes use the URL hash so the server needs no fallback rule: `#/analyze`, `#/review/:id`, `#/train`, `#/settings`.
- Layout: board with eval bar on the left (square, up to 640 px), panels on the right, stacked below 900 px.

**Store (web/state/store.ts)**

| Slice | State | Actions |
| --- | --- | --- |
| position | fen, view (PositionView), history (uci, san, fen), cursor | setFromInput, playMove, goTo, flip, reset |
| analysis | status, lines, depth, nps, abort controller | start, stop |
| narration | status, text, claims, mode (llm or template), level, error | explain, cancel, clear |
| overlays | arrows, highlights, preview (fen and ply while stepping a PV) | setHover, setClaimHighlight, enterPreview, exitPreview |
| review | reviewId, summary, plies, selectedPly, progress | load, select, startFromGame |
| train | socratic handle, hints, guess result, deck due list, current card, stats | startSocratic, hint, guess, nextCard, grade |
| settings | Settings object | load, update |
| health | Health object | refresh |
| ui | theme, open dialogs, toasts | toggle, push |

**Board component (components/board/)**

One SVG with viewBox 0 0 800 800, 100 units per square. Layers from back to front: squares, highlights (last move, selected, check), coordinates, pieces, legal-move dots, arrows, dragged piece.

| Prop | Meaning |
| --- | --- |
| board | Eight rank strings from PositionView |
| orientation | w or b |
| legalMoves | Used for targets and for deciding what is draggable |
| lastMove, check | Highlights |
| arrows | List of {from, to, kind, width}; kind is best, alt, threat, claim or human |
| highlights | Squares with a kind |
| interactive | False in preview mode and after a Socratic reveal |
| onMove(uci) | Called for a legal move; promotions open PromotionDialog first |

- Input: click a piece, click a target; or press, drag and release. Both use pointer events and work on touch.
- Pieces are SVG files in `assets/pieces/` named by colour and letter. Use a piece set whose licence permits redistribution, and record it in the README.
- Accessibility: squares are focusable with Tab (movable pieces and the selected piece's targets), Enter/Space selects, arrow keys always navigate moves and never move square focus, an `aria-live` region announces moves, and a text field accepts a move in SAN or UCI.
- Colours come from CSS variables in `tokens.css`: best arrow green, alternative blue, threat red, human-likely orange, claim purple.

**Components**

| Component | Behaviour |
| --- | --- |
| FenInput | One field plus Enter. Calls `/api/import/fen`, shows the rule that failed beside the field, shows warnings as chips ("assumed White to move"). Pasting text with `[Event` or a move list opens ImportDialog instead. Presets menu: start position and a few demo positions. Copy-FEN button. |
| EvalBar | Vertical bar from winPct, White at the bottom, 200 ms ease. Label shows pawns to two decimals or `M3`. Flips with the board. |
| PvLines | One row per Line: rank, eval badge, first move in bold, PV in SAN up to 8 plies. Hover draws the first move as an arrow. Click enters preview mode, then arrow keys step through the PV and Esc exits. A Play button applies the first move. |
| MoveList | SAN in pairs with colour-coded classification glyphs. Click jumps. Playing a move before the end of history truncates the rest (linear history, no variations in v1). |
| EvalGraph | SVG area chart of winPct by ply with dots at mistakes and blunders, a cursor at the current ply, click to jump, tooltip with ply, SAN and eval. |
| NarrationPanel | Buttons: Explain this position, What is threatened, Why was my move bad (when a played move exists). Level selector. Streams text with a caret. Verified claims show as chips and hovering a chip draws its squares and arrows. Template and hybrid modes show a badge, and the first request shows a loading state while the model server starts. A Show evidence drawer displays the packet from `/api/evidence`. Changing position cancels the stream. |
| ThreatToggle | Requests analysis with probes and draws the opponent's threat as a red arrow with its SAN. |
| HumanVsEngine | Horizontal bars of human move probabilities for the chosen rating beside the engine's lines, with the hard\_to\_find and popular\_mistake flags in words. |
| SocraticPanel | States: idle, asking, revealed. In asking the board is interactive and the first legal move is a locked guess after a confirm click. Three hint buttons show the remaining score cap. The reveal card shows rank, loss, classification, score and the best line, and starts the narration. |
| DeckPanel | Due count, one card at a time with "find the best move", result and next due date, plus the stats chart of mistakes by theme tag and by phase. |
| ImportDialog | Tabs: PGN (paste or drop a file), Lichess (username, max games, side), chess.com (username, month). Shows the imported games, lets the learner pick one and press Review. |
| ReviewPage | Board, summary (accuracy per side, count per classification), EvalGraph, MoveList, a Critical moments list (five largest losses) and buttons Explain this move, Make cards, Train on this game. Live progress bar while the review runs. |
| SettingsPanel | Edits every Settings key and saves with PUT /api/settings. |
| StatusBar | Engine dot (ok, busy, offline), pool usage, narrator mode and model state (stopped, loading, ready), Maia availability, current depth. |

**Main flows**

1. Paste a FEN. The app calls `/api/import/fen`, sets the position, and after a 250 ms debounce opens `/api/analyze/stream`. EvalBar and PvLines update at each depth until the target depth.
2. Drag a move. The app checks it against `legalMoves`, calls `/api/position` with the FEN and the move, renders the result, aborts the old analysis stream and starts a new one.
3. Press Explain. The app posts to `/api/explain`, reads the SSE stream, draws claim chips as they arrive and appends text deltas.
4. Import a game. The app posts the PGN, then `/api/reviews`, then listens on `/api/reviews/:id/events` and fills the graph and list as plies arrive.
5. Train. The app starts a Socratic round or pulls the due cards, collects a move, calls guess or grade, and then asks for the explanation.

**API client (web/api/)**

`client.ts` has one typed function per endpoint, using the shared zod schemas to parse responses. `stream.ts` reads SSE from a `fetch` response body, because EventSource cannot send POST. It returns an async iterator of events and a cancel function that aborts the request.

**Keyboard shortcuts**

| Key | Action |
| --- | --- |
| Left, Right | Previous, next ply (or PV step in preview) |
| Up, Down | Start, end of history |
| F | Flip board |
| E | Toggle engine analysis |
| X | Explain the current position |
| T | Toggle threat arrow |
| / | Focus the FEN field |
| Esc | Exit preview, close dialog, cancel stream |

**States and errors**

- Engine offline: a banner names the problem and the fix ("Stockfish not found at STOCKFISH\_PATH, run `bun run doctor`") and the board stays usable for setup.
- Narrator unavailable: template badge, no error toast.
- Request failure: toast with the error code and a Retry action. Invalid FEN stays inline in the field.
- Loading: skeleton rows in PvLines and a pulsing EvalBar until the first depth arrives.

**Performance**

- The server throttles analysis updates to 10 per second, and the client coalesces them per animation frame.
- Squares and pieces are memoized by content, arrows re-render only when the arrow list changes, and every superseded request is aborted.
- Respect `prefers-reduced-motion` by disabling the bar animation and piece slides.

## Import and validation

Import accepts FEN, PGN and online game sources, normalizes everything to canonical FEN, and rejects impossible positions with a named rule. A loose parser repairs harmless gaps and reports each repair as a warning, while `/api/position` stays strict.

**FEN import steps (chess/fen.ts, POST /api/import/fen)**

1. Clean the text: trim, collapse whitespace and newlines to single spaces, strip surrounding quotes and a leading `FEN:` label.
2. Recognize special inputs: the word `startpos`, and Lichess analysis URLs, where underscores in the path stand for spaces and are decoded back.
3. Repair field gaps and warn: piece placement only becomes `w - - 0 1` (warning "assumed White to move, no castling, no en passant"); four fields get `  0 1 `; five fields get `  1 `.
4. Parse the placement and counters with chessops, then build a position with strict setup checks.
5. Run the extra material checks below, repair soft problems with warnings, and return the canonical FEN inside a PositionView.

**Hard errors (422 invalid\_fen, with `details.reason`)**

| Reason | Rule |
| --- | --- |
| field\_count | Zero fields, or more than six |
| rank\_count | Not exactly 8 ranks |
| rank\_width | A rank does not add up to 8 squares (`details.rank` names it) |
| bad\_piece | Character outside pnbrqkPNBRQK and digits 1 to 8 |
| kings | Not exactly one king per side |
| pawns\_on\_backrank | A pawn on rank 1 or 8 |
| too\_many\_pawns | More than 8 pawns for one side |
| too\_many\_pieces | More than 16 pieces for one side |
| impossible\_material | Extra queens, rooks, bishops and knights beyond the starting count, added to the pawns, exceed 8 (not enough pawns could have promoted) |
| opposite\_check | The side not to move is in check |
| impossible\_check | The side to move is in check in a way no legal move could have caused (for example two sliders on one line) |
| bad\_turn | Side field is not w or b |
| bad\_counter | A counter is not a non-negative integer |

**Soft problems (repaired, returned as warnings)**

| Problem | Repair |
| --- | --- |
| Castling right without the king or rook on its home square | Remove that right and say which one |
| En passant square that no pawn could have just created | Drop it |
| Halfmove clock over 100 | Keep, warn that the fifty-move rule applies |
| Fullmove number 0 | Set to 1 |
| Position already checkmate, stalemate or insufficient material | Keep; `status` reports it |

**PGN import (chess/pgn.ts, POST /api/import/pgn)**

- Parse with chessops. Support several games per file (up to 50), headers, a `[FEN]` plus `[SetUp "1"]` custom start, and the result token.
- Keep the main line only. Variations, comments, NAGs and clock annotations are ignored. A warning counts the variations that were skipped.
- Replay every move. An illegal or unreadable move returns `invalid_pgn` with `game`, `ply` and the offending token. A game that stops early after a good prefix is stored with a warning "stopped at ply N".
- Reject `[Variant]` headers other than Standard with `invalid_pgn` and `details.reason = unsupported_variant`.
- Store in `games`. For pasted PGN, `source_id` is a SHA-1 of the movetext, players and date, so importing the same game twice returns the existing row.
- The learner's colour comes from the `side` field. Without it, PGN imports analyse both sides and decks are built from both.

**Online sources (server/importers/)**

| Source | Request | Notes |
| --- | --- | --- |
| Lichess user games | `GET https://lichess.org/api/games/user/{username}` with `max`, `since`, `Accept: application/x-chess-pgn` | Public data, no token. One request at a time, and on HTTP 429 return `upstream_error` with `retryAfter` of 60 s. |
| Lichess one game | `GET https://lichess.org/game/export/{id}` | Accepts a game URL or an 8-character id |
| chess.com month | `GET https://api.chess.com/pub/player/{username}/games/{YYYY}/{MM}` | JSON; each entry has a `pgn` field and the player names for side detection |

Both importers send a `User-Agent` that names the app, match the username case-insensitively to set `side`, and turn network failures into `upstream_error`. They run on the server, so the browser never calls those sites. Confirm current endpoint parameters in the M5 spike, since third-party APIs change.

**Trust boundary for imported text**

PGN comments, headers, usernames and event names are untrusted text. They are stored and shown in the game list but are never placed in an LLM prompt. Prompts contain only evidence-packet fields computed by code. This closes the prompt-injection path through a hostile PGN.

**Public functions**

| Function | Returns |
| --- | --- |
| parseLooseFen(input) | Position and warnings, or a typed FenError |
| checkMaterial(position) | Null or the failed reason |
| repairCastlingAndEp(setup) | Repaired setup and warnings |
| parsePgnText(text) | Game list with warnings |
| replayGame(game) | Plies with fenBefore, fenAfter, uci, san |
| fetchLichessGames(username, options) | PGN text and parsed games |
| fetchLichessGame(idOrUrl) | One game |
| fetchChesscomMonth(username, year, month) | Games |
| dedupeKey(game) | SHA-1 hex string |

**Validation test corpus (tests/fixtures/positions.json)**

At least 40 FENs, each with the expected outcome: the start position, positions after castling and en passant, bare placements, every hard-error reason above, every soft repair, checkmate and stalemate positions, and positions with promoted pieces at the material limit.

## Config, testing and milestones

The build runs in eleven milestones (M0 to M10, the last optional) that each end in a demo with stated acceptance criteria, and the learner can paste a FEN and see engine lines by the end of milestone 2. Configuration is environment-only, and the narration harness gates every prompt change.

**Configuration (server/config.ts)**

Bun loads `.env` automatically. `config.ts` validates every value with zod at startup and exits with one readable message if something is wrong.

| Variable | Default | Meaning |
| --- | --- | --- |
| HOST | 127.0.0.1 | Bind address; the server logs a warning for anything else |
| PORT | 3000 | HTTP port |
| STOCKFISH\_PATH | stockfish | Binary name or full path |
| ENGINE\_POOL\_SIZE | auto | Smaller of 4 and cores minus 1, at least 1 |
| ENGINE\_THREADS | 1 | Threads per Stockfish process |
| ENGINE\_HASH\_MB | 64 | Hash per process |
| ENGINE\_TIMEOUT\_MS | 30000 | Watchdog for one search |
| DEFAULT\_DEPTH | 18 | Interactive depth |
| DEFAULT\_MULTIPV | 3 | Candidate lines |
| LLAMA\_SERVER\_PATH | llama-server | Binary name or full path of the llama.cpp server |
| NARRATOR\_MODEL\_PATH | ./models/narrator.gguf | GGUF weights the server loads, installed by bun run models:fetch |
| NARRATOR\_MODE | model | model, hybrid or template |
| NARRATOR\_IDLE\_MINUTES | 30 | Stop the model server after this idle time; it restarts on demand. Other narrator options are in the local model runtime section |
| LC0\_PATH | unset | Enables Maia when set with the weights directory |
| MAIA\_WEIGHTS\_DIR | unset | Folder of Maia weight files |
| DB\_PATH | ./data/app.db | SQLite file |
| LOG\_LEVEL | info | debug, info, warn, error |

**Scripts (package.json)**

| Script | Does |
| --- | --- |
| bun run dev | Starts the server with the frontend bundler and hot reload |
| bun run start | Starts the server for normal use |
| bun run test | Runs unit and integration tests |
| bun run typecheck | Runs the TypeScript compiler without emitting |
| bun run doctor | Checks Stockfish (found, version 16 or newer, WDL supported), llama-server and the model file (hash matches the manifest), lc0 and Maia files, and database write access, and prints a checklist |
| bun run eval:narrator | Runs the narration quality harness |
| bun run models:fetch | Downloads the narrator GGUF listed in models/manifest.json, checks its SHA-256 and writes it to models/ |

**First run**

1. Install Bun.
2. Install Stockfish and llama.cpp with a package manager or release downloads, or set STOCKFISH\_PATH and LLAMA\_SERVER\_PATH.
3. Run `bun install`.
4. Copy `.env.example` to `.env` and run bun run models:fetch to download the narrator weights.
5. Run `bun run doctor` until every required check is green.
6. Run `bun run dev` and open `http://127.0.0.1:3000`.

**Test plan**

| Layer | Covers | How |
| --- | --- | --- |
| Unit: engine | UCI parser on recorded logs (cp, mate, bounds, multipv, wdl), win-percentage curve (0 gives 50, symmetric, saturates), cache key normalization | Table-driven bun tests with fixtures in `tests/fixtures/uci-logs/` |
| Unit: chess | FEN corpus, SEE on classic exchange positions, attack and defender maps, material checks | Hand-built positions with known answers |
| Unit: facts | Each fact type on at least one positive and one negative position: hanging, pin, fork, skewer, discovered, trapped, passed pawn, outpost, king shield | Golden facts per position |
| Unit: learning | Classification boundaries (4.9, 5.0, 9.9, 10.0, 14.9, 15.0), accuracy endpoints, SM-2 sequences, hint ladder never reveals the destination | Table-driven |
| Unit: narrator | Every claim verifier on true and false inputs, post-check detection of unknown SAN and squares, template output per level | Pure functions, mocked packets |
| Integration | Server against a scripted fake UCI engine (a Bun script that prints canned info lines): analyze, stream, review, Socratic, deck, crash and timeout injection, abort sends `stop` | Deterministic, no real engine needed |
| Integration: LLM | A stub HTTP server standing in for llama-server: a false claim is dropped, post-check triggers a regeneration, a crash falls back to template | Stub streams scripted tokens, errors and stalls |
| Real engine smoke | Ten FENs with known forced mates at depth 12 return the mating move | Tagged slow, run on demand |
| Frontend | Pure board logic (square to coordinates, promotion detection, arrow geometry), store reducers, SSE parser | bun test; manual checklist for drag and touch |
| Golden packets | Evidence packets for 15 reference positions | Diff on change, reviewed by hand |

**Narration eval harness (scripts/eval-narrator.ts)**

It runs the real pipeline over 200 fixture positions and played moves and prints one report. A prompt or model change needs a report that meets the targets, and the harness runs once per candidate model file to choose the default.

| Metric | Definition | Target |
| --- | --- | --- |
| Claim precision | Verified claims divided by claims selected in stage A | 0.90 or higher |
| Post-check flag rate | Explanations with a flagged sentence after regeneration | 2 percent or lower |
| Coverage | Explanations that mention at least one of the two highest-salience facts | 70 percent or higher |
| Length compliance | Explanations within the level's word limit | 100 percent |
| Template fallback rate | Fallbacks while the model server is healthy | 0 |
| Latency | Time to first token, tokens per second, and time to done, excluding engine time; reported per machine | Report p50 and p95 |
| Memory | Peak memory of the model server, and tokens per explanation | Report mean |

An optional judge pass scores clarity and teaching value on a fixed rubric with a second model, so two prompt versions can be compared on the same positions.

**Milestones**

| # | Deliverable | Depends on | Acceptance criteria |
| --- | --- | --- | --- |
| M0 | Project skeleton, config, logger, health route, doctor script, UciProcess and parser | none | `bun run doctor` is green and `GET /api/health` shows the engine name |
| M1 | Chess core, FEN import, `/api/position`, board rendering and click-to-move | M0 | All corpus FENs behave as listed; the board draws the start position and plays legal moves through the API |
| M2 | Pool, analyze, cache, analysis stream, EvalBar, PvLines, PV preview | M1 | A pasted FEN shows 3 lines deepening to depth 18; making a move aborts the old search and the pool is idle within 500 ms |
| M3 | Fact modules, SEE, null-move probes, evidence endpoint, evidence drawer | M2 | 15 golden packets pass; threatBefore is skipped when the side to move is in check |
| M4 | Local model runtime (llama-server manager, model fetch), claims, verifier, narrator, SSE, levels, hybrid and template modes | M3 | The harness meets every target for the chosen model file; with no model file the app still explains in template mode |
| M5 | PGN, Lichess and chess.com import, review job, classification, EvalGraph | M2, M3 | A 40-move game reviews with live progress and every classification boundary test passes |
| M6 | Socratic mode with hints and reveal narration | M4, M5 | No hint names the destination square; scores match the hint caps |
| M7 | lc0 and Maia wrapper, HumanVsEngine panel, flags | M4 | Panel is hidden without lc0; with Maia the top-5 probabilities sum to 100 or less and the flags fire on fixtures |
| M8 | Blunder deck, SM-2, due list, stats | M5 | Answers are withheld until graded; a review makes deduplicated cards; SM-2 table tests pass |
| M9 | Settings page, shortcuts, dark mode, accessibility pass, README | M1 to M8 | The manual checklist is complete and a fresh clone runs from the README alone |
| M10 | Optional fine-tuned narrator: dataset script, verified distillation, LoRA run, GGUF export | M4, M5 | The tuned file beats the base file on claim precision and post-check pass rate in the harness |

**Risks and assumptions to verify**

| Risk | Mitigation |
| --- | --- |
| chessops API details (attack sets, setup errors) differ from this spec | M1 spike; the Position wrapper isolates the library, so chess.js is a fallback |
| Older Stockfish lacks WDL output | doctor requires version 16 or newer; the curve fallback in winprob.ts covers a missing wdl field |
| lc0 verbose move output differs by version | M7 spike; Maia stays optional |
| A small local model adds an unchecked statement to the prose | Post-check, up to two regenerations, removal of failing sentences, hybrid mode, template fallback |
| Depth 18 with 3 lines feels slow on a laptop | Progressive stream, cache, lower default depth in Settings |
| Lichess or chess.com change their APIs | Isolated in `importers/`; M5 spike confirms parameters |
| The chosen model's weights, format or licence change | A pinned hash in models/manifest.json, the path is an environment variable, and the licence is read before any redistribution |
| Hostile PGN text steers the LLM | Trust boundary: imported text never enters prompts |
| The app has no login | Binds to 127.0.0.1 and warns on any other host |
| The chosen model is too slow or too weak on the user's hardware | M4 compares every candidate, hybrid and template modes exist, the server loads lazily, and Settings can pick a smaller file |
| The installed llama.cpp build is too old for the model architecture | Doctor checks the build, and the README names a minimum release confirmed in M4 |
| Licence terms limit bundling the weights | Read the LFM and Gemma terms before bundling; fetch-on-install avoids redistributing the weights |

**After v1**

- Add endgame tablebase probing (for example the public Lichess tablebase API) so explanations can state exact outcomes such as "theoretical draw" instead of an engine guess.
- Speak the explanations with text-to-speech so the engine literally talks.
- Mine positions where Stockfish and Maia disagree most and where the engine move is the only move, and turn them into a puzzle set.
- Build a weakness model from theme tags over time and generate a weekly practice plan.
- Compare quantizations (Q4\_K\_M against Q5 and Q8) on the narration harness and keep the smallest file that holds quality.

## Sources

Model availability and licence names below come from these pages as shown in search results in December 2026. Confirm each on the page before building on it.

- [Liquid AI: LFM model collection](https://docs.liquid.ai/lfm/key-concepts/models) for GGUF availability, llama.cpp support and trainable checkpoints.
- [Liquid AI: LFM overview](https://www.liquid.ai/lfm) for LFM2.5 350M and its llama.cpp GGUF release.
- [LFM2 1.2B GGUF on Hugging Face](https://huggingface.co/LiquidAI/LFM2-1.2B-GGUF) for the Q4\_K\_M and llama.cpp usage.
- [LFM2.5 2.6B GGUF on Hugging Face](https://huggingface.co/lmstudio-community/LFM2.5-2.6B-GGUF) for the larger LFM build.
- [LM Studio: LFM2](https://lmstudio.ai/models/lfm2) for the LFM Open License v1.0 name.
- [Google: Gemma with llama.cpp](https://ai.google.dev/gemma/docs/integrations/llamacpp) for serving Gemma 4 GGUF through llama-server.
- [Google Developers Blog: Gemma 4 12B on a laptop](https://developers.googleblog.com/en/bringing-gemma-4-12b-to-your-laptop-unlocking-local-agentic-workflows-with-google-ai-edge/) for the laptop positioning.
- [DEV Community: Gemma 4 complete guide](https://dev.to/linnn_charm_2e397112f3b51/gemma-4-complete-guide-architecture-models-and-deployment-in-2026-3m5b) for E4B GGUF availability and the tokenizer fix note.
