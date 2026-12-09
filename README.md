# Talking Stockfish

Local Bun app in strict TypeScript. Deterministic chess code and Stockfish supply chess facts; a local narrator explains their verified evidence. `SPEC.md` is the full plan. This checkout implements **M0 through M4**, with real-model M4 acceptance pending.

## Run

1. Install Bun **1.3.3 or newer, 1.x**. M1 board/FEN features need no Stockfish or model. For engine health/doctor, install Stockfish **16 or newer**; no binary is bundled or automatically installed.
2. Run `bun install`.
3. Copy `.env.example` to `.env`; set `STOCKFISH_PATH` if Stockfish is not on `PATH`. Paths with spaces work without shell quoting inside the value.
4. Set `NARRATOR_MODE=template` for no-download narration, or configure an approved pinned model after evaluation. Missing weights fall back to template mode; no model is chosen by default.
5. Run `bun run doctor` when checking engine/model readiness. Failures are real failures and give a nonzero exit code; missing Stockfish does not block the M1 board or APIs.
6. Run `bun run dev`, then open `http://127.0.0.1:3000/#/analyze`. `bun run start` serves a normal bundled build; `dev` enables Bun frontend HMR and watches backend code. `GET /api/health` remains available for diagnostics.

Configuration comes only from environment variables; Bun also loads `.env`. Defaults and supported settings are in `.env.example` and validated together at startup. Unknown ambient environment variables are ignored. Invalid values produce one readable message and exit nonzero. `HOST` is restricted to `127.0.0.1`, and the server binds that address explicitly.

`GET /api/health` reports the actual engine name/version, state, current capacity, narrator milestone status, optional Maia availability, and SQLite status. It returns 200 when the M0 engine/database are healthy, otherwise 503. Missing Stockfish does not prevent the diagnostic route from starting: the engine fields contain `null` identity, zero capacity, and an actionable error. An unavailable SQLite file is also reported rather than hidden. Health's `ok` covers the M0 services; `narrator.state="not_implemented"` and `maia.available=false` explicitly describe deferred components.

## Verify

```sh
bun run typecheck
bun run test
bun run doctor
```

Tests use a scripted fake UCI subprocess and temporary SQLite files, requiring no real engine or model. Parser fixtures cover cp, mate, bounds, MultiPV, WDL and malformed records. Integration tests cover handshake/fragmented stdout, options, search, fresh readiness, abort/stop draining, command injection, crash/restart, timeouts and shutdown. The test command also checks import boundaries and cycles.

Doctor checks Bun, configuration, a real Stockfish UCI handshake/version/WDL search, and SQLite write access. In model/hybrid mode it additionally checks `llama-server --version` and the model's size/SHA-256 against `models/manifest.json`; absent files or manifest entries fail. Template mode explicitly skips those checks. The minimum llama.cpp build and a model will be selected in M4; doctor prints this limitation instead of inventing a supported version. Maia is optional unless either of `LC0_PATH` and `MAIA_WEIGHTS_DIR` is configured, in which case both must be usable.

## Boundaries and layout

- `shared/`: UCI/health/error and M1 position contracts, with request/response schemas. Position and health types derive from those schemas. Analysis/score/line contracts and win probability are implemented in M2; narration types remain deferred.
- `server/config.ts`, `log.ts`, `index.ts`, `http/`: environment validation, JSON logging with request IDs, startup/shutdown and health.
- `server/engine/uci-{parser,process}.ts`: UCI records and one subprocess, bounded handshake, search serialization, stop draining, 30-second watchdog, crash recovery with 1/2/4-second backoff. Output scores remain relative to the side to move. `search` accepts either depth or movetime and returns a bestmove record (null for terminal engine output); `stop` waits for the matching bestmove. Aborted searches reject after draining.
- `server/chess/{fen,position}.ts`: strict validation, tolerant import, canonical serialization and the immutable Position wrapper. The engine uses the same strict FEN guard.
- `server/db/`: opens SQLite and tests a rolled-back write. M2 installs the versioned analysis cache schema; later application tables remain deferred.
- `web/`: React 18, Zustand and the M1 SVG board. Remaining server/web modules are explicit future-milestone stubs. M2 adds the engine pool, analysis API/stream and PV UI; M3 adds the fact extractor, probes, evidence API and drawer; narrator and training remain deferred.
- `scripts/`: doctor, server watch launcher, and import checks. Narrator eval/model download/dataset scripts are deferred until their milestones and are not advertised as working commands.
- `tests/{unit,integration,fixtures}/`: deterministic M0 tests and UCI fixtures.

M0 originally started one engine. M2 now starts `ENGINE_POOL_SIZE` processes and health reports their actual available capacity and leased count. Other future settings are validated but do not activate unimplemented features. `dev` now also uses Bun’s HTML bundler for TSX, CSS and local SVG assets. Ctrl-C/SIGTERM closes HTTP, kills the engine (including during recovery), and closes SQLite.

## Spec decisions

- The host setting's "warn for other hosts" conflicts with design rule 4. M0 follows rule 4 and rejects other bind addresses.
- The spec lists Health fields but no null/error/unimplemented representation or status codes. M0 makes unavailable identity nullable, adds state/error, uses 503 when engine/database is down, and explicitly marks the narrator unimplemented.
- The full doctor checklist includes later optional runtimes. M0 checks them when configured/required by narrator mode; template mode needs no narrator model or llama-server. The default remains `model` as specified, so an unconfigured checkout does not fake an all-green result.
- No real recorded UCI logs were provided. The parser's checked-in fixtures are representative transcripts based on the spec's sample; the fake engine is explicitly identified as a test fixture.
- No model or minimum llama.cpp release is chosen before the M4 evaluation. The manifest is empty, and no weights, fetcher or narration behavior is fabricated.

Runtime references: [Bun subprocess API](https://bun.sh/docs/runtime/child-process), [chessops source/API](https://github.com/niklasf/chessops).

## M1: board and FEN workflow

The board renders the backend’s eight rank strings. Legal moves, SAN, capture/promotion/check flags, status and material all come from the server. No chessops or other rules engine ships to the browser. Click a piece then a highlighted square, or press and release it on a target. Arrow keys move square focus and Enter/Space selects; the move field accepts an exact SAN or UCI from `legalMoves`. Promotion opens a keyboard-accessible modal with the server’s four choices.

FEN import accepts placements, partial fields, `startpos`, quoted/labelled FENs, and Lichess analysis URLs. Errors stay beside the input and repairs appear as warnings. Presets, copy canonical FEN, flip/reset, and history navigation work without Stockfish. Playing from an earlier ply truncates future history. A failed request preserves the current board; superseded requests are aborted. The offline banner reports unavailable engine services without blocking play.

Original geometric SVG pieces in `web/assets/pieces/` were drawn for this project and are dedicated to the public domain under **CC0-1.0** ([CC0 terms](https://creativecommons.org/publicdomain/zero/1.0/)). They contain no third-party artwork or fonts.

### M1 API

- `POST /api/position` with `{ "fen": "<six-field FEN>", "moves": ["e2e4"] }` returns a `PositionView`. Moves are optional; when supplied, `history` contains each resulting canonical FEN and SAN, and `lastMove` describes the final move. For an empty list history is empty and lastMove is absent. Moves are applied sequentially and an illegal move returns 422 with its one-based `details.ply`; no partial position is returned.
- `POST /api/import/fen` with `{ "input": "startpos" }` returns the PositionView fields plus `warnings: [{code, message}]`.
- Invalid JSON/schema fields return 400, bodies over 1 MiB return 413, and invalid positions/moves return 422. API responses carry `x-request-id`. FEN failures include `details.reason`, and rank-width failures also include `details.rank` (1–8).

### M1 spike and spec decisions

- Kept pinned **chessops 0.15.0** after an executable spike (`tests/unit/chessops-spike.test.ts`). Legal destinations encode castling as king-to-rook; Position exposes standard `e1g1`/`e1c1` UCI and rejects rook-target aliases. Promotions enumerate q/r/b/n. Setup validation and `isImpossibleCheck` are separate checks. Attackers/defenders are geometric (pinned pieces count; x-rays do not). SEE and fact modules remain M3.
- `Position.fromFen` is tolerant as the core table requires. `Position.fromStrictFen` and `/api/position` require six fields, reject line breaks and do not silently repair castling, impossible en passant, or fullmove zero. `parseLooseFen` is exposed by `position.ts`; `fen.ts` holds the internal validation and serialization without an import cycle.
- The spec defines default repairs for one/four/five fields but leaves two/three unspecified. Tolerant import fills trailing gaps with `- - 0 1` as appropriate and warns. Other counts fail with `field_count`. Cleaning whitespace, labels, quotes and special inputs is normalization.
- Added `bad_castling` for malformed/duplicate/non-orthodox castling syntax and strict unrecoverable rights, and `bad_en_passant` for strict implausible en passant. The spec supplies no hard-error names for these cases. Import drops any implausible en-passant token with a warning; malformed castling syntax fails. Chess960 file-letter rights are rejected.
- Canonical FEN follows chessops: an en-passant target is serialized only when a legal en-passant capture exists (also matches the spec’s post-e4 example). A geometrically plausible double-push target with no legal capturer is accepted even by strict parsing and normalized to `-`, without a repair warning. Impossible targets are repaired only by import. Import also verifies the target and pawn source squares are empty.
- Counters are non-negative JavaScript safe integers; fullmove is positive after repair. Both chessops `toSetup` and `makeFen` clamp clocks, so our serializer writes the four canonical position fields plus the preserved counters. A move that would overflow the safe-integer range fails with `bad_counter` before returning a new position. Halfmove >=100 sets core `status().fiftyMoveRule` and API `status.fiftyMove`; import warns above 100 as specified. These draw/status flags do not automatically forbid further legal exploration.
- Material feasibility uses the spec’s aggregate starting counts: excess Q/R/B/N plus remaining pawns must be <=8; <=8 pawns and <=16 pieces are checked separately per side. This validates the listed static constraints, not complete historical reachability of every position.
- M1 renders the analyze workspace only. PGN detection/import, engine panels, overlays/PV arrows, other pages and later keyboard shortcuts remain in their assigned milestones. Pointer input supports release-to-target; animated drag previews and the full touch/accessibility pass are deferred.

### M1 verification

`tests/fixtures/positions.json` contains 64 expected outcomes covering every specified hard-error reason, all soft repairs, terminal states, promoted material limits, special inputs, castling and en passant. Both unit tests and actual HTTP imports exercise the entire corpus. Additional tests cover immutable play, SAN/flags, all promotions, castling through check, pinned en passant, attacks, material, body limits, error mapping, API history and client history truncation/failure/cancellation. Perft matches start depth 3 = 8,902 and Kiwipete depth 2 = 2,039. All integration tests use either the M0 fake UCI or a deliberately missing engine path.

Browser acceptance check: rendered the start board and original SVG pieces, rejected an illegal e2–e5 click, played e2–e4/e7–e5 through the API, used keyboard selection and SAN entry, dragged g1–f3, and promoted a7–a8 to a knight with the resulting insufficient-material status. Verified FEN repair warnings, inline invalid-FEN errors, reset/flip and inspected the layout screenshot. Captured browser errors were the expected unavailable-engine 503 and deliberately invalid import 422. Desktop checks were performed in Orchestrator’s Browser panel; physical touch devices were not tested.

Final validation: `bun run test` — 163 passed, 0 failed; `bun run typecheck` and import/cycle checks passed. Development-mode position HTTP tests — 7 passed. `bun build web/main.tsx --target browser` succeeded with no chessops in the bundle. Oversized uploads are drained without buffering beyond 1 MiB before the JSON 413 response, preserving Bun 1.3.3 keep-alive framing; tests cover both declared-length and chunked uploads followed by another request.

## M2: engine analysis and PV exploration

`POST /api/analyze` accepts `{fen, depth?, multipv?, movetime?, fresh?}`. Depth is 1–30 (default `DEFAULT_DEPTH=18`), MultiPV 1–5 (default `DEFAULT_MULTIPV=3`), and optional movetime is 1–30,000 ms and replaces the depth limit. All input FENs use strict M1 validation. `GET /api/analyze/stream?fen=…&depth=18&multipv=3` emits complete MultiPV depths from 6 onward as `progress`, spaced at least 100 ms apart, then one `done` AnalysisResult. Fast searches queue their completed depths rather than silently dropping them. Cache hits emit only `done`. Streams send 15-second comment heartbeats; a failure after headers is an `error` event using the usual API error envelope. Disconnects, explicit Stop, superseded positions and early generator return cancel the search and drain its `bestmove` before reusing the slot.

The priority/FIFO pool serves interactive work before reviews before probes/prefetch. With multiple engines, reviews cannot occupy the final slot. Startup can retain a healthy subset of engines; health reports actual capacity. A crashed slot's existing M0 recovery runs while queued tasks can use other idle slots. No real engine is substituted when Stockfish is missing.

The SQLite cache migrates transactionally to schema version 1, stores successful depth results, supports deeper/more-MultiPV hits and slices extra lines, and prunes oldest rows above 200,000. Aborted, timed, invalid-PV and incomplete-depth results are not cached. Every PV is replayed through Position on the server to produce legal SAN. Scores and WDL become White-relative exactly once; WDL supplies expected score when available, otherwise the specified cp curve is used. Mate/stalemate positions bypass the engine entirely.

The board opens analysis after a 250 ms debounce, coalesces updates per animation frame, and displays three PV rows with depth, White evals, bold first moves and up to eight SAN plies. Hover/focus draws the first-move arrow. Click a row to preview; Left/Right or the preview controls step through backend-generated positions, and Escape exits. Preview never changes the main FEN/history, and board/SAN input is disabled there. Play applies a line's first move to the main position. The vertical eval bar flips with the board and respects reduced-motion preferences. Analysis has loading, stop, error/retry and terminal states; board/import still work with no engine.

### M2 spec decisions and limits

- The core model's `Line {rank, move: Move, score: Score, depth, pvUci, pvSan}` wins over the flattened HTTP example. AnalysisResult also includes `score` (best line or terminal score) and `winner` (colour or null), so terminals have an explicit result despite having no lines. `evidence` remains null. `facts: true` and `probes: true` return 400 until M3; false is accepted.
- Rule 5 takes precedence over warming a depth search with a previous position's hash: all uncached depth searches send `ucinewgame` plus `isready`, even with `fresh: false`. Optional movetime searches honor fresh (default true), are time-dependent and never read/write the depth cache. Final results exclude runtime counters; progress carries nps/time. This avoids pool-history dependence with the default one thread per engine. Protocol reference: [official Stockfish UCI documentation](https://github.com/official-stockfish/Stockfish/wiki/UCI-Protocol-and-Stockfish-Commands). Bit-for-bit reproducibility with `ENGINE_THREADS>1`, differing engine builds/hardware, and real Stockfish behavior is not proven by a scripted fixture; multithread scheduling can change searches.
- The SHA-1 key uses canonical first-four-field FEN, MultiPV and an engine namespace containing advertised engine name/version, Threads, Hash and result format. Cache eligibility additionally requires the full canonical FEN, including both clocks, to match. Clocks can affect rule-50 evaluation and engine WDL; ignoring them risks false hits. Different clocks replace the same normalized key's row rather than reuse it. Per the spec, a deeper or wider cached result can satisfy a shallower/narrower request, so the returned depth may exceed the request.
- Progressive updates require all `min(multipv, legal move count)` exact, non-bound lines at that depth. The final result keeps the deepest exact record for each rank. Illegal engine PVs fail without polluting the cache. A terminal mate is score `mate: 0` with an explicit winner and winPct 0/100; stalemate is cp 0 and winPct 50.

### M2 verification

The unchanged M1 baseline at `61928c6` passed all **163 tests** before implementation. M2 uses only the existing local Bun dependencies and the scripted fake UCI fixture; no software, Stockfish, models or copied engine source were installed/added.

Automated checks exercise priority/FIFO scheduling, review reservation, queued abort, release/drain on task failure, persistent cache/migration/pruning, cp/mate/WDL orientation, terminal bypass, bound rejection, legal SAN PVs, complete depths 6–18 at <=10 Hz, request validation, SSE parsing, stale client streams/previews, timeout recovery, and cancellation via direct analysis, HTTP disconnect, early generator return and a move through the actual client store plus HTTP server. The cancellation acceptance tests assert pool busy=0 and state=idle in **less than 500 ms** with the cooperative fake engine. Actual HTTP/SSE tests assert three lines through depth 18. Browser checks verified pasted-FEN analysis, three rendered SAN rows, eval bar, PV keyboard stepping, Escape restoration, flip and Play; screenshots were inspected and no browser errors were captured.

**Still required after Stockfish installation:** repeat pasted-FEN three-line/depth-18 and move/abort-to-idle timing acceptance against real Stockfish, confirm genuine score/WDL/PV behavior and cold-search reproducibility, and measure laptop responsiveness. The fake engine proves application plumbing and cancellation mechanics, not chess strength, real search duration or real-engine stop latency. A process that ignores `stop` is handled by the existing search watchdog, not guaranteed idle within 500 ms.

Final M2 validation: `bun run test` — **187 passed, 0 failed**; `bun run typecheck`, import/cycle checks, `git diff --check`, and a browser-target bundle succeeded. No chessops appeared in the frontend bundle.

## M3: deterministic position evidence

`POST /api/evidence` accepts `{fen, move?, depth?, multipv?}` with strict six-field FEN and legal UCI move validation. Depth/MultiPV use the M2 defaults and limits. It returns the shared, schema-validated `EvidencePacket`: canonical position and piece lists, White evals, up to five lines with eight SAN/UCI plies and material balances, top twelve facts per side with stable `f1…` IDs, threat probes, and version/engine/depth metadata. An optional played move adds its rank, mover-relative win percentages/loss, classification, flags, destination exposure, newly hanging/defended pieces, discovered attacks, threat response/creation, and refutation. Its resulting position is actually analysed; an outside-top-N move never borrows another candidate's score. No imported prose or LLM output enters the packet.

`POST /api/analyze` now accepts `facts: true` to attach the packet and `probes: true` to include probes as well. Either flag produces evidence; neither changes the M2 analysis stream. With no played move, threatAfter explicitly says `no_move`. Evidence requests use depth limits; combining facts/probes with movetime returns 400. `POST /api/evidence` always requests probes.

The **Show evidence** drawer displays per-side neutral fact sentences, salience and IDs, probe results/reasons, and expandable raw JSON. Loading, failure/retry, close and Escape work. Changing the position or entering a PV preview cancels and clears the request, and late responses cannot replace the new position's evidence. This is inspection UI; the narrator and claim verifier still belong to M4.

### M3 chess logic

All fourteen fact types are implemented in TypeScript: hanging, pin, fork, skewer, discovered, trapped, mate threat, only move, material, king safety, pawn structure, activity, development and passed race. `computeFacts(position)` and the chess/SEE helpers run without an engine, database or external service. Code was written for this project; no Stockfish source was copied or adapted.

`Position.see(legalMoveOrUci)` uses a least-valuable-legal-capturer swap list, rechecks king safety, reveals x-rays as occupancy changes, puts kings last, and backpropagates optional captures. It handles quiet exposure, all initial promotions, recapture promotions and en passant. Values are integer **pawns**, with 1/3/3/5/9 material; engine evals remain centipawns. Geometric attack/defender maps include pinned pieces, while profitable captures and SEE filter moves that expose the capturing king. This is static exchange analysis, not a full tactical search.

Before probes flip the current turn and clear en passant. After probes play the supplied move, then flip back to the mover. Both validate the synthetic FEN before searching, preserve the clocks/castling rights, use exact cached depth-14/MultiPV-1 analysis at pool priority 2, and propagate cancellation. `threatBefore` returns `in_check` without any search when the current side is checked. A checking played move returns `move_gives_check` for threatAfter. Stalemate returns `terminal`; an invalid flip returns `illegal_flip`. A threat is real at a mover-relative loss of at least 10 percentage points, or when its first legal move captures or mates.

### M3 spec decisions

- Rule 5 wins over the requested wall-clock generated-at field: `meta.generatedAt` is explicitly `null`. There are no runtime counters or timestamps in packets. Passing the completed packet through its shared schema also fixes JSON key order across cold and SQLite-cache paths.
- Evidence uses an **exact depth/MultiPV cache namespace**, including the existing engine/options identity, and cold-hash searches. M2's interactive deeper/wider cache reuse stays intact. Evidence endpoints require `ENGINE_THREADS=1` (400 otherwise); real engine reproducibility still depends on the same binary/build/settings and needs a real smoke run.
- Facts have discriminated, typed data schemas. The `side` is the affected side for hanging/trapped/king/structure/material facts, and the acting side for pins/skewers/forks/discoveries/mates. Tactics for the non-moving side use a validated turn flip with en passant removed; an illegal flip suppresses those candidates. Direct mate-in-one facts are for the actual moving side; opponent mates come from a real probe. Stable ties sort by type, side and typed data before assigning IDs. Salience caps at 100.
- FEN alone cannot prove castling or development history. `king_safety.castled` means the king occupies c1/g1 or c8/g8 on its own back rank, not a claim that castling occurred. The king zone is the adjacent ring plus three squares two ranks forward; the shield is the three squares one rank forward.
- Phase is endgame at total non-king material <=26, or <=36 with no queens; otherwise opening through move 12, then middlegame. Passed races require a queenless endgame. Pawn distance counts remaining ranks, and king distance is Chebyshev distance to promotion; these facts do not claim a forced promotion. Piece labels explicitly include pawn `P` (for example `Pe4`).
- `seeAtDestination` is the negative of the opponent's best profitable SEE capture after the move, or zero. It differs from `Position.see(move)`, which includes any material the initial move captured. `parriesThreat` checks the same opponent move after play and whether it still wins material by SEE or mates. A vanished capture/mate is parried; a still-legal quiet, evaluation-only threat is conservatively not marked parried. Classification follows the specified best/only-move precedence and loss bands; review accuracy/themes remain M5.

### M3 verification

The unchanged M2 head `6aeb481` passed **187 tests** before edits. Final M0–M3 validation: **241 passed, 0 failed**; `bun run typecheck`, import/cycle checks and `git diff --check` pass. No software or dependencies were installed; the fresh worktree reused already installed M2 dependencies.

Fifteen checked-in packets in `tests/fixtures/evidence/` cover the start position with a played move, absolute/relative pins, skewer, fork, discovered check, trapped knight, king shield, pawn structure/races, outpost, check, checkmate, stalemate, promotion and en passant. The `evidence` fake-UCI mode emits scripted constant scores and legal PVs for those positions; its scores are synthetic test inputs, not chess assessments. Golden tests compare both stored content and byte-identical warm/cold output. Separate known-answer tests check each fact type positively/negatively, attack maps on all 64 squares against Position, SEE exchanges/special moves/pins/kings, sacrifice material dips/recovery, threat thresholds and zero-search check skips, played-move/refutation facts, priority/cache isolation, validation/cancellation, and drawer/client state. Existing M0–M2 fake-engine modes remain self-contained.

Browser verification with the fake engine: opened the drawer, inspected both sides' facts, expanded raw JSON by keyboard, changed FEN and observed the drawer close, then reopened it on a checked king and observed `Skipped (in check)`. No browser errors were captured.

**Still required with real Stockfish:** run doctor and real-engine mate smoke tests; inspect depth-14 threat probes and their WDL/evaluation swings on representative tactical positions; verify repeated cold evidence requests are identical for the same engine/build/options; measure end-to-end evidence latency and cancellation responsiveness. Fake UCI tests establish application behavior, not real search quality, timing or engine reproducibility. Stockfish was unavailable for this milestone.

## M4: verified local narration

M4 implements typed claim selection, independent position/PV verification, the local llama-server manager/client, model and hybrid generation with retries, deterministic template fallback, `POST /api/explain` SSE, level selection, claim highlights, a resumable hash-checked fetcher and the narration harness. Historical M0–M3 notes above describe those milestones at delivery; this section supersedes their deferred-narrator status. No database migration or migration-runner change was needed.

Set `NARRATOR_MODE=template` for a no-download setup. In model/hybrid mode an absent model, unsupported build, insufficient RAM, load failure or repeated server crash falls back to template narration with a reason. Stockfish is still needed for nonterminal engine evidence; missing Stockfish continues to leave board/FEN features available, and terminal positions can be explained without a search. The runtime is lazy, bound to an ephemeral **127.0.0.1** port, passed `--offline`, hash-checked against the manifest, stopped on idle/shutdown and restarted after one crash. Health reports narrator idle/loading/ready/template state and a failure reason. No position or imported text is sent off-machine. Only the explicit model-fetch script accesses model hosting.

The panel offers Explain this position, What is threatened, and Why was my move bad when a move exists. A level or position change cancels and clears stale narration. Claim hover/focus highlights squares/arrows. One stream per client is enforced with an optional `x-narration-client` identifier (the panel supplies a random ID; API callers without a header share the local default). Explain accepts the SPEC.md request fields and returns ordered `status` (when needed), `evidence`, `claims`, `token`, `postcheck`, `done` events; failures after headers are `error` events. The final mode is `model`, `hybrid` or `template`.

**Trust and spec decisions:**

- Verification lives in `server/facts/narration.ts`, exposed as a context to the narrator. Facts are recomputed from root/after-played/replayed-PV positions, never trusted because they appeared in a packet. Existing import boundaries remain intact. Engine rankings, probes and expected scores remain authoritative engine evidence rather than being judged by a model.
- Added typed `position_fact`, `played_move`, and `compare_moves` claims because the taxonomy lacks structural facts and summary/comparison assessments. These use recomputed facts, code classification and supplied engine scores. Principles are separately marked and never verified.
- Drafts are buffered until post-check, so rejected tokens never appear as a verified explanation. Upstream TTFT is measured separately from the later UI token emission. This chooses the trust rule over displaying unchecked prose live. Post-check validates surface SAN/squares/piece locations and some unsupported tactical terms; it is not a proof of arbitrary natural-language semantics. Only code-verified chips receive the verified label. Real-model quality remains gated by the harness.
- Question-specific selection covers best, played move, threat and comparison. Compare currently requires both requested legal moves among the top five engine lines; missing evidence returns a typed error instead of an invented comparison. Human-versus-engine HTTP requests require Maia (M7). Follow-up currently gives an explicitly evidence-limited summary; arbitrary user text is never sent to the model. Optional grammar-assisted classification/claim selection and extra follow-up searches are not enabled.
- Narration cache is bounded in memory, keyed by canonical packet JSON, level/type/comparison/question, model SHA, requested mode, prompt version and generation settings. A transient healthy-model template fallback is not cached. The hybrid wrapper is limited to 40 words, with factual sentences supplied by code; every final output respects 90/150/220-word level caps.

### M4 verification and remaining acceptance

```sh
bun run typecheck
bun run test
NARRATOR_MODE=template bun run eval:narrator --fixture-packets
bun run models:fetch  # list only; no network or weights downloaded
```

The harness's real path uses **200 unique checked-in legal FEN/played-move cases** and real Stockfish, excluding engine time from narration metrics. The offline smoke path uses 15 synthetic M3 golden packets × three levels and cannot claim real acceptance. Its current result is **45/45 template outputs, claim precision 1.00, post-check flags 0%, top-fact coverage 100%, length compliance 100%**. The smoke command gates those four applicable metrics. Real runs additionally gate healthy-server template fallback = 0, warm upstream TTFT p95 <2 s, narration p95 <10 s, cold load <30 s, complete uncached evidence and telemetry. Coverage conservatively requires a rendered top-fact sentence, and the timing gate applies to all explanations rather than only 120-token ones.

Tests run the real pipeline against a scripted OpenAI-compatible loopback server and a fake llama-server subprocess: fragmented SSE, false claims, regeneration, lower retry temperature, crash/timeout fallback, hybrid wrappers, abort/supersession, lazy startup, size/hash/build/RAM checks, idle stop, shutdown and crash limits. Template HTTP tests use fake Stockfish with no weights. These prove application behavior, not model intelligence or Stockfish quality.

**Real-model M4 acceptance is pending.** No file has been chosen and no model performance or real Stockfish claim is certified. [Candidate files, exact byte counts, licences, compatibility caveats and approval/run commands](models/README.md) list all six planned files (28.303 GB total). No weights/software were downloaded or installed. Before acceptance, obtain approval for the candidate weights and any needed llama.cpp update, run real Stockfish smoke/determinism checks, load each candidate and retain a passing 200-case report. The installed b8110 supports the tested transport but lacks Gemma4 architecture; actual per-file minimum builds, RAM calibration, real generation latency and semantic quality are unmeasured.

Final M4 checks: **343 tests passed, 0 failed** across 22 files; typecheck, import/cycle checks, frontend bundle and `git diff --check` passed. The final full run includes the focus/hover correction and proxy isolation regression. Browser checks with fake Stockfish and no weights exercised first-request missing-model fallback and reason, advanced three-line narration, threat narration, clearing stale text on a move, played-move narration, level selection and claim hover/focus. Browser error capture was empty. Real doctor found llama-server b8110 and failed exactly for absent Stockfish and GGUF; the real harness exited nonzero with no acceptance result.

Model transport also fails closed when proxy environment variables are present on Bun 1.3.3; see the model notes. The proxy regression test proves both generation and lazy startup avoid any HTTP request in that case.
