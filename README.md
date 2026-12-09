# Talking Stockfish

Local Bun app in strict TypeScript. Stockfish supplies chess facts; a local narrator will explain them in later milestones. `SPEC.md` is the full plan. This checkout implements **M0 and M1**.

## Run

1. Install Bun **1.3.3 or newer, 1.x**. M1 board/FEN features need no Stockfish or model. For engine health/doctor, install Stockfish **16 or newer**; no binary is bundled or automatically installed.
2. Run `bun install`.
3. Copy `.env.example` to `.env`; set `STOCKFISH_PATH` if Stockfish is not on `PATH`. Paths with spaces work without shell quoting inside the value.
4. For M0/M1, set `NARRATOR_MODE=template`. The narrator runtime arrives in M4; no model is selected in the empty `models/manifest.json` yet.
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

- `shared/`: UCI/health/error and M1 position contracts, with request/response schemas. Position and health types derive from those schemas. Future analysis/narration types and win probability are deferred.
- `server/config.ts`, `log.ts`, `index.ts`, `http/`: environment validation, JSON logging with request IDs, startup/shutdown and health.
- `server/engine/uci-{parser,process}.ts`: UCI records and one subprocess, bounded handshake, search serialization, stop draining, 30-second watchdog, crash recovery with 1/2/4-second backoff. Output scores remain relative to the side to move. `search` accepts either depth or movetime and returns a bestmove record (null for terminal engine output); `stop` waits for the matching bestmove. Aborted searches reject after draining.
- `server/chess/{fen,position}.ts`: strict validation, tolerant import, canonical serialization and the immutable Position wrapper. The engine uses the same strict FEN guard.
- `server/db/`: opens SQLite and tests a rolled-back write. No application tables or migrations are installed in M0.
- `web/`: React 18, Zustand and the M1 SVG board. Remaining server/web modules are explicit future-milestone stubs. Engine pool, analysis, facts, narrator and training remain deferred.
- `scripts/`: doctor, server watch launcher, and import checks. Narrator eval/model download/dataset scripts are deferred until their milestones and are not advertised as working commands.
- `tests/{unit,integration,fixtures}/`: deterministic M0 tests and UCI fixtures.

M0 starts one engine rather than the M2 pool, so health reports capacity 1 when ready. `ENGINE_POOL_SIZE` is validated now and reserved for M2. Other future settings are validated but do not activate unimplemented features. `dev` now also uses Bun’s HTML bundler for TSX, CSS and local SVG assets. Ctrl-C/SIGTERM closes HTTP, kills the engine (including during recovery), and closes SQLite.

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
