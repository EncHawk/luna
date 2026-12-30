# Luna: development guide

A local Bun/TypeScript chess workspace: Analyze, game Review, Opening prep, a spaced-repetition Blunder deck, and Settings. Socratic practice remains available through Review and deck links. This branch integrates **M0–M9**. Deterministic chess code and engine evidence supply the facts; narration emits typed, verified claims and falls back to templates. See [SPEC.md](../SPEC.md).

## Start from a local clone

These milestone branches are local and have not been pushed. Clone the repository that contains them (replace the example source path with yours):

```sh
git clone /absolute/path/to/luna talking-stockfish
cd talking-stockfish
git switch ao/stockfish/m9-polish
bun --version
bun install --frozen-lockfile --ignore-scripts
cp .env.example .env
NARRATOR_MODE=template bun run start
```

Use **Bun >=1.3.3, <2** ([Bun installation](https://bun.sh/docs/installation)); Node/npm are not required. Open **http://127.0.0.1:3000/#/analyze**. If that port is busy, prefix the last command with `PORT=3039` and open that port. `bun run dev` adds frontend HMR and watches the backend; `start` bundles the frontend for normal use. Stop with Ctrl-C. Keep `.env` and `data/` local; both are ignored.

No Stockfish, GGUF, lc0 or Maia file is bundled or fetched at startup. Without them you can import/set up a FEN, play legal moves, promote, navigate history, save Settings and import PGNs. Fresh analysis, review scoring and Socratic scoring need Stockfish. Previously completed reviews and saved deck answers can still be used without it. The app names missing engines and offers diagnostics; `/api/health` honestly returns **503** if Stockfish or SQLite is unavailable. A missing optional narrator/Maia does not make otherwise healthy engine/database services fail.

```sh
bun run typecheck
bun run test
bun build web/index.html --outdir /tmp/talking-stockfish-web --target browser
NARRATOR_MODE=template bun run doctor
```

Tests use temporary SQLite databases, scripted UCI/lc0/llama fixtures and recorded importer responses: no engines, online accounts or weights are needed. `test` includes import-boundary/cycle checks. Doctor uses actual configured files and processes, never installs anything, and exits nonzero for a missing required runtime. With no Stockfish, its Stockfish failure is expected; template mode skips llama/model checks and unconfigured Maia is optional.

## Optional engines and local narration

Install these yourself only when wanted, then set their paths in `.env` and restart. Commands below are installation instructions, not actions performed by this milestone.

### Stockfish 16 or newer

On macOS with Homebrew: `brew install stockfish`. On Linux/Windows, obtain the matching OS/CPU archive from the [official Stockfish download page](https://stockfishchess.org/download/), extract it, and use the executable inside it. On Unix, make the extracted binary executable with `chmod +x /absolute/path/to/stockfish`. Set `STOCKFISH_PATH=/absolute/path/to/stockfish` (Windows: the full `.exe` path), or leave `stockfish` when it is on PATH. No shell quotes are needed around spaces inside `.env` values. Run `NARRATOR_MODE=template bun run doctor`; it checks UCI identity/version, WDL search and SQLite. Keep `ENGINE_THREADS=1` for reproducible comparisons.

### llama.cpp and an approved GGUF

On macOS with Homebrew: `brew install llama.cpp`. For other platforms use the official [llama.cpp installation instructions](https://github.com/ggml-org/llama.cpp/blob/master/docs/install.md) and their prebuilt release or build procedure. Set `LLAMA_SERVER_PATH` to the installed `llama-server` executable and check `llama-server --version`.

Review [models/README.md](../models/README.md) for the six exact pinned files, byte counts, licences and runtime floors. No candidate has yet passed real-model acceptance. For example, after accepting the **730,893,248-byte** LFM2-1.2B file and its LFM Open License:

```sh
bun run models:fetch
bun run models:fetch --model LFM2-1.2B-GGUF --accept-license
```

The first command only lists candidates; the second explicitly downloads that one file and verifies size/SHA-256. Set `NARRATOR_MODEL_PATH=./models/LFM2-1.2B-Q4_K_M.gguf` and `NARRATOR_MODE=model`, then run `bun run doctor`. The configured floor is llama.cpp **b8110** for the two smallest LFM candidates, **b10287** for the other four; real file/tokenizer compatibility still needs verification. The model guide includes per-candidate evaluation commands and acceptance gates. Do not treat those floors as a real inference certification.

**Code order** is the default and needs no llama process or GGUF. Code builds verified facts and writes every explanation. Optional model mode returns only schema-constrained JSON selecting fact IDs; it never supplies English. Invalid selection or runtime failure uses code order. Legacy hybrid settings use the same JSON-only path. The local runtime stays on loopback; proxy guards prevent sending evidence through ambient proxies. See [BOARD-CONTEXT.md](BOARD-CONTEXT.md) for the current contract and [FINETUNE.md](FINETUNE.md) for the deferred JSON-selector training recipe.

### lc0 and original Maia-1

On macOS with Homebrew: `brew install lc0`. For other platforms use [official lc0 releases/build instructions](https://github.com/LeelaChessZero/lc0). The wrapper requires **lc0 0.31.2+**, `WeightsFile` and `VerboseMoveStats`; backend compatibility must be checked with your actual binary. The documented macOS 0.32.1 package is a candidate, not certified here.

Obtain original **Maia-1**, not Maia-2/3, weights from [the official pinned weights directory](https://github.com/CSSLab/maia-chess/tree/749204cf5979ce7f8b0412e804a4ee7c83c49ff8/maia_weights). For a first run download just [maia-1500.pb.gz](https://raw.githubusercontent.com/CSSLab/maia-chess/749204cf5979ce7f8b0412e804a4ee7c83c49ff8/maia_weights/maia-1500.pb.gz) into `models/maia/`, preserving that filename and compression. Review GPL-3.0 and preserve upstream notices. Verify its **1,258,199 bytes** and Git blob identity `651551e2603c3efba9c6ded3b87da302c40722fb` (`git hash-object models/maia/maia-1500.pb.gz`), then record `shasum -a 256` for your local file. Optional supported filenames are `maia-1100.pb.gz`, `maia-1300.pb.gz`, `maia-1700.pb.gz` and `maia-1900.pb.gz`; exact sizes/identities, package information and real acceptance steps are in [models/maia/README.md](../models/maia/README.md).

Set `LC0_PATH=/absolute/path/to/lc0` and `MAIA_WEIGHTS_DIR=./models/maia`; restart and run `NARRATOR_MODE=template bun run doctor` with real Stockfish too. Doctor checks a complete legal policy for every installed supported rating. The app uses deterministic **nodes-1 policy**, not a deep lc0 search; bars describe move preference, not winning chances. Human versus engine is hidden without usable lc0/weights; status shows Maia unavailable and Stockfish/board/import still work. The selector contains installed ratings only. A missing saved rating visibly falls back to the first installed rating; selecting another saves the new default.

## Settings and everyday use

Luna (the local Ollama model named by `LUNA_MODEL`) writes every explanation in the app and answers every question: the **Insights** tab on Analyze, Review (side lines included), Guess reveals, graded deck cards and Prep Studio, and the human-move comparison. A played move is judged from the position before it, with Stockfish analysing it before Luna answers; each answer is checked against the engine lines and tried up to twice more when the check fails; anything still unbacked is marked "unverified". Without Ollama the panel shows how to install the model; there is no template fallback in the app. Guess hints are still written by code, because they must not give the answer away; the hint level is saved in Settings. The code narrator described above now serves only `/api/explain` and its evaluation scripts.

Open **Settings** to edit every shared preference: hint level, analysis depth/MultiPV, review depth, human rating, threat visibility, board orientation and theme. Save persists only changed keys to local SQLite. Those saved keys override environment defaults on future starts; untouched keys continue following `.env`. Binary paths, directories, resource/port limits and logging remain startup environment settings. Depth/MultiPV apply to new analysis (Luna always uses the depth it was trained on); review depth applies to new jobs. Existing stored review evidence stays reproducible.

Theme offers **System**, **Light** and **Dark**; System follows OS changes. Auto orientation follows the side to move; White/Black fix a preferred side and F temporarily reverses that preference. Settings/shortcuts never reveal answers in Guess or the deck. Human rating is shared with Analyze's selector; E also pauses its automatic comparison requests. Threat probes and human probabilities appear only on Analyze, preserving learning-mode boundaries.

Import a PGN via **Import game**, or use the public Lichess/chess.com tabs. Pick a game and start **Review**; live progress, classified moves and the evaluation graph fill as plies finish. Select a ply and ask Luna to explain it; the question carries its stored verdict. **Make cards** adds suitable errors to the Blunder deck; choose/grade a move there to reveal the accepted answer and schedule. **Train on this game** starts Socratic guessing from eligible review positions; hints cap the available score, a confirmed guess locks the move, and the scored confirmation reveals analysis/narration. Importers access the chosen public game service with an app-named User-Agent; positions/narration remain local. No user account or cloud inference key is needed.

| Key | Action |
| --- | --- |
| Left / Right | Previous / next ply, or PV step in preview; Right at the end of a line plays Stockfish's best move for the side to move, from depth 12 (Analyze, Review, Openings, and Train/Practice once the answer is shown) |
| Up / Down, Home / End | Start / end of history or PV |
| Space | Play the engine's best move on Analyze |
| A | Toggle the engine best-move arrow on Analyze (saved in Settings) |
| Right-drag / right-click | Draw an arrow / circle; Shift red, Alt or Ctrl blue, both yellow; left-click clears |
| F | Flip the current board |
| E | Toggle automatic analysis and human comparison on Analyze |
| X | Explain the current position/move; only after answer reveal in learning modes |
| T | Toggle opponent threat on Analyze |
| / | Open Analyze if needed and focus FEN |
| Esc | Exit preview, close a dialog, cancel active analysis/narration/review |

On Analyze, playing a move from an earlier ply keeps the old line and adds a side line (no truncation); arrows step one ply along the active line. **Position tools** annotates the current move (one of ! ? !! ?? !? ?! plus a comment), promotes or deletes side lines, copies or downloads the analysis as PGN with variations, comments and NAGs, copies the FEN, and loads a PGN (first game, side lines and comments included) into the tree. Opening names use the committed CC0 chess-openings dataset by default. An `openings.tsv` with `eco`, `name`, `pgn` columns beside the database overrides it; the app never downloads opening data. Board colours, piece size, coordinates, animation, sounds and the best-move arrow are under Settings → Board display.

Shortcuts ignore editable fields, active dialogs and browser modifier chords. Arrow keys always step through moves; Tab reaches movable pieces and targets, and Enter/Space selects them. A SAN/UCI field is another way to enter moves. The skip link and route headings support keyboard navigation. Dialogs trap focus and restore their opener; import tabs support arrows/Home/End. Status, error and result messages have live/alert labels; rating bars and board squares have names. Both palettes have tested >=4.5:1 text/muted/button/error contrast and reduced-motion preferences disable animation. This is a focused accessibility pass, not a screen-reader certification.

Configuration is validated at startup and HTTP bodies at the boundary. `HOST` is loopback-only. `DB_PATH` defaults to `./data/app.db`; migrations run automatically: **005 v1→2**, **007_deck v2→3**, **009_settings v3→4**, **010_opening_prep v4→5**, **011_prep_studio v5→6**. M4/M6/M7 add no migrations. Keep a copy of the local database before changing versions if it contains games you want to preserve. See [.env.example](../.env.example) for all startup options and [SPEC.md](../SPEC.md) for API/design rules.

## Prep Studio

**Openings** opens a local study board: studies, chapters, a variation tree, comments/NAGs and persisted arrows/circles, plus annotated multi-chapter PGN import/export. **Choose an opening** shows a card per curated family (board after three moves each, name underneath) and adds only the one you pick, or search all 3,865 named lines in Theory. Mark a chapter as your White/Black repertoire; new practice/engine branches require explicit adoption. Curated names are not frequency statistics.

**Explore current position** or **Explore line endpoint** explicitly starts budgeted, sequential engine discovery. Depth, node/time caps, MultiPV, branch/ply/position caps and an overall action budget are configurable. Default exploration uses 500 ms/search, at most eight positions, four new plies and an eight-second action budget. Completed analysis is SQLite-cached by normalized FEN and search options. Stop/navigation cancels work; saved frontiers resume on explicit action. There is no always-on background exploration.

The Insights panel is Luna: ask about the position, the move just played or any explored candidate, with hover mini-boards on every move Luna names. Explore lists the critical positions, novelties, surprises and swings it found. Playing a move records its book/repertoire status and a bounded engine verdict. **Memory** ranks recurring problem positions, scans already-imported games without an engine batch, and sends selected weak spots to the existing SM-2 review deck. Unknown verdicts remain pending.

Keyboard board/SAN entry, move-tree navigation, labelled shape fields, visible focus, reduced motion and a stacked phone workspace are included. **/** focuses opening search; **Escape** stops current work. Chapters autosave with revision conflict protection. See [PREP-STUDIO.md](PREP-STUDIO.md) for algorithms, JSON contracts, fixtures and desktop/phone layout; `tests/browser/prep-studio-phone.html` is a 390×844 layout fixture for the isolated port-3021 app. Credits: lichess-org/chess-openings, CC0 public domain; provenance is in `vendor/chess-openings/`.

## M9 verification checklist

The automated checks use fake runtimes; they establish deterministic behaviour, not real chess/model quality. Desktop browser checks cover the final M7 merge as well.

- [x] Narration level navigation/reload regression: run `bun run tests/browser/levels.ts`, open its printed loopback URL, and require `Level checks passed: 13/13`. Uses the production App, temporary SQLite and temporary fake-engine wrappers; Ctrl-C stops both test servers and all child processes.
- [x] Settings save/reload, partial updates, validation and failed-save preservation; saved defaults affect actual requests.
- [x] Light/dark themes inspected; System CSS, contrast and reduced-motion rules checked.
- [x] Keyboard-only board/SAN, history/PV navigation, F/E/X/T/Slash/Esc, typing guards and training answer boundaries.
- [x] Mouse drag, legal targets, promotion/underpromotion dialog and cancellation; import-tab keyboard navigation and focus restoration.
- [x] Synthetic `PointerEvent` with `pointerType="touch"`: tap-tap and press-drag-release in both orientations, both promotion paths, cancelled drag (7/7). Run `bun run tests/browser/touch.ts`, open its printed loopback URL, and require `Touch checks passed: 7/7`. The harness uses the production Board and position API; it stubs native pointer capture because synthetic IDs are not registered by Chromium.
- [x] Analyze template fallback, Review import/live progress/explain/graph, card creation/grading, Socratic hint/guess/reveal, Maia configured/unconfigured paths.
- [ ] Physical touch device: tap and drag a move, promote, cancel, scroll around the board, and check both orientations. User verification remains required.
- [ ] Real Stockfish: forced-mate corpus, 40-move live review, real classification/evidence performance and resource use.
- [ ] Real GGUF/llama: load each approved candidate, run 200-case quality/latency/memory gates before selecting a default.
- [ ] Real lc0/Maia: verify backend/weights, nodes-1 transcript, complete policy/rating switches/flags and cancellation per the Maia guide.

Mobile-polished layouts are a v1 non-goal. Synthetic touch coverage does not claim physical-device testing. Fresh-clone validation results are recorded below after following this guide against the final merged branch.

## Fresh-clone check (10 December 2026)

Cloned this local repository into `/tmp/luna7-m9-fresh`, checked out `ao/stockfish/m9-polish` at `7eb2cee` (after the M7 merge), and followed the commands above. Bun 1.3.3 installed all **18 packages** from an existing local cache using `--frozen-lockfile --ignore-scripts --cache-dir /tmp/luna7-m9-package-cache`; no registry access or runtime/model download was used. `bun.lock` stayed unchanged (SHA-256 `65ddefdd87b9489460c6fc8d4c2ce7928ea2182a3e773f9eb684fc8cf938672e`), and the clone stayed clean with dependencies/config/data ignored.

Typecheck, import boundaries/cycles, **514/514 tests (39 files)** and the 141-module frontend build passed in that clone. `cp .env.example .env` followed by `NARRATOR_MODE=template PORT=3039 bun run start` served the real app. Browser play applied e2–e4 with no engine, Settings remained usable, and Maia was hidden/unavailable. Health returned the expected 503 with the missing-Stockfish path; doctor exited 1 for precisely that required failure, with SQLite OK and narrator/Maia skipped. No real-engine/model acceptance is inferred from this check.

## Earlier milestone decisions

The notes below preserve implementation history and original milestone validation. Their old setup/status statements describe that milestone; the guide above describes the integrated application.

<details>
<summary>M0–M8 delivery notes and design decisions</summary>


Local Bun app in strict TypeScript. Deterministic chess code and Stockfish supply chess facts; a local narrator explains their verified evidence. `SPEC.md` is the full plan. This checkout integrates **M0–M5, M7 and M8**, with real-model M4 and real-Maia M7 acceptance pending.

## Run

1. Install Bun **1.3.3 or newer, 1.x**. M1 board/FEN features need no Stockfish or model. For engine health/doctor, install Stockfish **16 or newer**; no binary is bundled or automatically installed.
2. Run `bun install`.
3. Copy `.env.example` to `.env`; set `STOCKFISH_PATH` if Stockfish is not on `PATH`. Paths with spaces work without shell quoting inside the value.
4. Set `NARRATOR_MODE=template` for no-download narration, or configure an approved pinned model after evaluation. Missing weights fall back to template mode; Automatic prefers an already-installed Ollama gemma4:e2b; it never pulls a model.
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

The board renders the backend’s eight rank strings. Legal moves, SAN, capture/promotion/check flags, status and material all come from the server. No chessops or other rules engine ships to the browser. Click a piece then a highlighted square, or press and release it on a target. Keyboard move entry is Tab to a movable piece, Enter/Space to select it, then Tab to a target and Enter/Space; arrow keys never move square focus, they always step through moves (←/→ one ply, ↑/↓ start/end) on every board page unless you are typing in a field or a modal dialog or the promotion picker is open; the move field accepts an exact SAN or UCI from `legalMoves`. Promotion opens a keyboard-accessible modal with the server’s four choices.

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

Outside Analyze, best moves played with Right live in the temporary side-line store (`web/state/explore.ts` `forward`, `web/hooks/engineLine.tsx`): they are never added to a stored review, card, chapter or repertoire memory, and nothing is searched or played before an answer is revealed.

Analyze remembers the deepest answer per position for the session, unfinished searches included: a known position shows it at once, and a played move the engine had already looked at starts from the rest of that line. The board opens analysis after a 250 ms debounce, coalesces updates per animation frame, and displays three PV rows with depth, White evals, bold first moves and up to eight SAN plies. Hover/focus draws the first-move arrow. Click a row to preview; Left/Right or the preview controls step through backend-generated positions, and Escape exits. Preview never changes the main FEN/history, and board/SAN input is disabled there. Play applies a line's first move to the main position. The vertical eval bar flips with the board and respects reduced-motion preferences. Analysis has loading, stop, error/retry and terminal states; board/import still work with no engine.

### M2 spec decisions and limits

- The core model's `Line {rank, move: Move, score: Score, depth, pvUci, pvSan}` wins over the flattened HTTP example. AnalysisResult also includes `score` (best line or terminal score) and `winner` (colour or null), so terminals have an explicit result despite having no lines. `evidence` remains null. `facts: true` and `probes: true` return 400 until M3; false is accepted.
- Rule 5 takes precedence over warming a depth search with a previous position's hash: all uncached depth searches send `ucinewgame` plus `isready`, even with `fresh: false`. The one exception is the Analyze board's stream (`live`): it keeps the hash between moves, prefers the engine that holds it, and caches under its own namespace, which reviews and evidence never read. Optional movetime searches honor fresh (default true), are time-dependent and never read/write the depth cache. Final results exclude runtime counters; progress carries nps/time. This avoids pool-history dependence with the default one thread per engine. Protocol reference: [official Stockfish UCI documentation](https://github.com/official-stockfish/Stockfish/wiki/UCI-Protocol-and-Stockfish-Commands). Bit-for-bit reproducibility with `ENGINE_THREADS>1`, differing engine builds/hardware, and real Stockfish behavior is not proven by a scripted fixture; multithread scheduling can change searches.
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

## M5: imports and game review

M5 adds game import and review to the M0–M3 base. The integrated checkout also includes the M4 narrator and M8 deck described below. Open **Import game** on the analyze/review page, paste or drop a PGN, select an imported game, then press **Review selected game**. Pasting PGN headers or a move list into the FEN field also opens the dialog. Lichess and chess.com tabs fetch public games on the server; the browser only calls this app. Existing imports are available when reopening the dialog.

Reviews use exact, cold-hash depth **16**, MultiPV **3** analysis at pool priority 1 by default. Adjacent plies share their boundary position's result: an N-ply game makes N+1 analyzer calls, with cache hits and terminal positions needing no new engine search. Every completed ply is committed before its SSE event. The page shows live progress, a White-relative win-percentage graph, classified moves, per-side accuracy/counts and five largest losses. Graph points and move buttons select backend-rendered positions; Left/Right step plies, Up/Down go to the start/end. Completed and partial reviews survive reloads.

### M5 API and storage

- `POST /api/import/pgn` accepts `{pgn, side?}`; Lichess accepts `{username, max?, since?, side?}` or `{game: "https://lichess.org/abcdefgh"}` (also an 8-character id). chess.com accepts `{username, year, month, side?}`. Each returns `GameSummary[]`, including import warnings. Online usernames match case-insensitively to detect side; explicit side wins. Without a side, pasted PGN represents both sides. Side is learner metadata: reviews still classify both players.
- `GET /api/games?limit=50&offset=0`, `GET /api/games/:id`, and `DELETE /api/games/:id` list, retrieve and remove imports. Deletion drains active jobs before cascading their review rows. Games include canonical `initialFen`, headers and a FEN before/after every ply. Imported headers are untrusted text rendered through React; these fields never enter narration packets or model prompts.
- `POST /api/reviews` accepts exactly one of `{gameId}` or `{pgn}`, plus optional `depth` (10–24), `multipv` (1–5), and learner `side`; it returns 202 `{reviewId}`. Inline PGN must contain one game. `GET /api/reviews/:id` returns state, scores, stored before/after analyses, classifications and results. `POST /api/reviews/:id/cancel` waits for search draining.
- `GET /api/reviews/:id/events` first replays persisted progress/plies, then streams `progress {done,total}`, `move ReviewPly` and `done Review`. `done` means the job ended; inspect status for `done`, `failed` or `cancelled`. Disconnecting the final subscriber cancels its running job; a job can run before its first subscriber connects. Cancelled work keeps its completed plies. A server restart marks interrupted queued/running jobs failed instead of leaving them stuck.
- `005_review.sql` adds `games`, `reviews` and `review_plies`, with foreign-key cascades and atomic progress writes. It upgrades schema **1 to 2** without discarding analysis cache rows. M5 accepted versions 1/2; M8 adds the version-3 deck schema described below. M4 adds no database migrations. Additional JSON columns preserve the validated replay/analysis contracts alongside the spec's queryable fields. Review state lives in `web/state/review.ts`, leaving the main analysis store unchanged.

### M5 decisions and boundaries

- chessops intentionally skips unreadable tokens. A bounded lexical guard checks complete mainline tokens before replay, so errors name the actual `game`, one-based `ply` and `token`. Illegal/unreadable moves reject the whole import. A clean prefix with no result token is accepted with `stopped at ply N`; comments, clock annotations, NAGs and variations are ignored, and skipped variations are counted. Only Standard PGN is supported. `[FEN]` requires `[SetUp "1"]`. Imports are atomic, limited to 50 games and 1 MiB of PGN/request data.
- PGN deduplication hashes canonical mainline moves, starting position, players and date, ignoring annotations. Lichess uses its game id when present in Site; chess.com uses the recorded game URL. Reimport returns the existing row, including its original learner side. It does not silently edit that row.
- Upstream downloads also have a 1 MiB response bound, a 30-second timeout and no redirects. A monthly archive over 50 games is rejected with an actionable message to download/split its PGN rather than silently truncate it. HTTP/network/response failures become `upstream_error`; HTTP 429 includes `details.retryAfter=60`. Lichess requests are serialized. Both services receive `TalkingStockfish/0.1 (+https://github.com/EncHawk/luna)` as User-Agent.
- Loss is nonnegative mover-relative percentage points, with best/only-move precedence as specified. `missed_mate` recognizes signed White-relative mates and terminal winners. Accuracy follows the published formula; loss zero is exactly 100 to remove the rounded coefficients' 0.0001-point artifact. A side with no reviewed moves has null accuracy. Review theme tags currently identify `missed_mate`, with other losses of at least 5 points tagged `positional`; detailed theme extraction is deferred.
- Review narration is integrated: **Explain this move** uses `/api/reviews/:id/explain` with stored before/after analyses and M4 verification/template fallback. **Make cards** connects to M8. **Train on this game** remains disabled until M6; the blunder deck is available now.

Endpoint spike: on 2026-12-09, recorded two public games from **DrNykterstein** using Lichess's PGN `max=2` export, and selected two unchanged game objects from **Hikaru**'s public chess.com January 2026 monthly response. No machine-user account was queried. Fixture provenance is in `tests/fixtures/imports/README.md`; all automated importer tests use those files without network access. References checked: [official Lichess export parameters](https://github.com/lichess-org/api/blob/master/doc/specs/tags/games/api-games-user-username.yaml), [chess.com PubAPI guidance](https://support.chess.com/en/articles/9650547-what-is-the-pubapi-and-how-do-i-use-it). This app is not affiliated with chess.com.

### M5 verification

The initial M0–M3 base at `1b8061f` passed **241 tests**. M5's deterministic acceptance test imports a real legal 40-move fixture, observes progress while status is running, receives all 80 classified plies, asserts **81** analyzer calls at exact depth 16/MultiPV 3/priority 1, checks stored results after reopening SQLite, and requires no installed Stockfish. Boundary tests cover 4.9/5.0/9.9/10.0/14.9/15.0, best/only-move precedence, both score orientations, missed mates and accuracy endpoints. Additional tests cover PGN limits/errors/custom starts/dedupe, recorded importer HTTP responses and errors, migration/cache preservation, cancellation/disconnect/draining, deletion cascades, restart failure recovery, stream replay, graph orientation and stale UI requests.

Final automated validation: **277 passed, 0 failed**; `bun run typecheck`, import/cycle checks, browser bundle build and `git diff --check` passed.

Browser checks with fake UCI: imported the 80-ply PGN through the dialog, observed live progress at 11/80 and completion at 80/80, selected a graph point, stepped the board by keyboard and reloaded the persisted review. No browser errors were captured. Fake-engine scores are synthetic and make no claim about this game's chess quality.

**Still required with real Stockfish:** doctor and real-engine mate smoke tests; review a full game at depth 16/MultiPV 3 to inspect classification quality and missed mates; measure real review latency, progress cadence, cancellation and responsiveness while interactive analysis competes for the reserved pool slot. No software, engine or model was installed for M5.

## M8: blunder deck and spaced repetition

M8 builds on M0–M3 plus M5; this integrated checkout also includes M4 narration. On a **completed** review, press **Make cards**, then **Open blunder deck**, or open `#/train` from the header. Choose a move on the board or in the SAN/UCI list and press **Grade answer**. Only after grading does the UI reveal the best/accepted moves, the original game move, themes and next due date. Saved reviews can create and grade cards without an installed engine or narrator. When an engine is available, creation enriches missing threat evidence with depth-14 null-move probes; grading never searches. M6 hints and Socratic game training remain separate.

### M8 API and scheduling

- `POST /api/deck/from-review` accepts `{reviewId, side?}` and returns `{created, skipped}`. Only mistakes/blunders become cards. Explicit side wins over review/import learner side; absent both, both players contribute. Incomplete, failed and cancelled reviews return 400. `skipped` counts eligible positions already in the deck, not non-mistakes or filtered sides. Creation is atomic and repeatable; duplicates retain their original answers, tags, source and schedule.
- `GET /api/deck/due?limit=20` accepts 1–100, returns oldest-due cards first (creation time and id break ties), and contains **no answers, played move, analysis or scheduling internals**. Public cards include only id, normalized FEN, tags, phase, optional source game/ply, dueAt and state. State is `new` before any answer, `learning` below two successful repetitions (including lapses), otherwise `review`.
- `POST /api/deck/:id/grade` accepts `{move: "e2e4", ms: 4800, hintsUsed: 0}`. Legal UCI is required, including promotion suffix. Timing is a nonnegative safe integer and hintsUsed is 0–3. Quality is computed on the server: wrong=1, correct with any hint=3, unhinted correct in **strictly under** 5000 ms=5, other correct=4. The UI currently sends zero hints. Illegal input neither reveals the answer nor writes a log/schedule. Success returns `{correct, answer: {bestMove, accepted, playedMove}, schedule}` with server-rendered Move objects. Grades for a future-due card are rejected to prevent accidental duplicate submissions. A grade and its log commit together.
- `GET /api/deck/stats` returns total unique cards, currently eligible due count, today's new-card allowance, zero-filled `byTag`/`byPhase` counts and `recurringPattern` (null when empty; alphabetic tie-break). Stats count unique deck positions, not repeated occurrences or answers. A card can count under several tags. The Train dashboard renders both distributions.

SM-2 starts at ease **2.5**, reps **0**, interval **0**, due immediately. Each grade updates ease using the spec formula, floored at 1.3; successes schedule 1 day, 6 days, then the previous interval times the **updated** ease, rounded to the nearest whole day. Quality below 3 resets reps to zero, schedules 1 day and increments lapses. Due timestamps are epoch milliseconds; an interval day is exactly 24 hours.

### M8 spec decisions and merge notes

- Normalized identity is the canonical first four FEN fields, including castling and only legal en passant, stored as a playable six-field FEN with clocks `0 1`. Clock-only differences deduplicate. Phase is computed from the **original** review FEN before clock normalization. Accepted answers use the stored review MultiPV lines: line 1 plus any line within 2 mover-relative win-percentage points. No new search is invented to expand a narrow review's accepted set.
- At most **20 first grades of new cards per local calendar day** are allowed, enforced by persisted first-answer logs. Repeated due-list reads do not consume the allowance. Each response includes at most the remaining allowance of new cards; concurrent/stale lists still cannot grade beyond the cap. Scheduled learning/review cards bypass that cap. The boundary is local midnight on the server, so the app follows the machine's time zone. Card creation itself is unlimited.
- Theme rules derive from deterministic move facts, tactical geometry and stored before/after analyses, replacing M5's coarse tags for cards. `ignored_threat` requires a real threatBefore probe and a failure to parry it. Stored probes are reused; M5 reviews without probes are enriched at depth 14/priority 2 when the engine is available. An absent, crashed or timed-out engine falls back to stored analysis and geometry, leaving unsupported threat tags absent; it never fabricates a probe. Aborting creation cancels/drains the search before writing any cards. Offline-created duplicates keep their original tags on re-creation. Other implemented tags are hung_piece, missed_tactic, missed_mate, allowed_tactic, king_exposed, endgame_technique and positional.
- Cards survive source game deletion (`game_id` becomes null), retaining their original ply and scheduling history; card logs cascade only when the card is deleted. There is no card-delete API in M8.
- **Migration sequence is final: 005 upgrades 1→2, then 007_deck.sql upgrades 2→3.** M4 adds no database migrations and does not change the runner, so no reconciliation with M4 is needed. Keep the filename **007_deck.sql**: the runner imports migrations explicitly and does not require contiguous file numbers. Versions 1/2 upgrade transactionally here; unknown versions remain errors.

### M8 verification

The requested fast-forward to `d329bfc` passed the unchanged **277-test** baseline. Final validation: **307 tests passed, 0 failed**, plus `bun run typecheck`, import/cycle checks, browser bundle build and `git diff --check`. No software, Stockfish or narrator model was installed; the worktree reused existing dependencies, which are ignored by Git.

Acceptance is covered by tests for answer withholding before grading, a fresh fake-UCI review creating cards, normalized FEN deduplication, learner-side defaults/overrides, accepted alternatives and SM-2 quality/interval/ease/lapse sequences. Additional checks cover all theme rules, missing-threat probe enrichment, offline/timeout fallback, illegal/duplicate grades, persisted logs, daily new limits, scheduled-card allowance, migration/cache/review preservation, game deletion, stats and stale frontend requests.

Browser acceptance with fake UCI and a temporary database: made four cards from a completed review, selected a board move, graded it, observed the answer and one-day schedule, saw due count 4→3 and new allowance 20→19, then advanced to a new card with the previous answer cleared. Theme/phase charts rendered, the screenshot was inspected and no browser errors were captured. Real Stockfish chess quality, probe latency and physical touch behavior remain untested.

## M4: verified local narration

Current board-context/Ollama behavior is documented in [BOARD-CONTEXT.md](BOARD-CONTEXT.md): full root board plus replayed endpoints, 3/8/12-ply horizons, parsed board-checked phrasing, 8192-token default context, and Automatic preferring existing local Gemma E2B. The GGUF runtime and verified template fallback remain available. Narration is text only.

M4 implements typed claim selection, independent position/PV verification, the local llama-server manager/client, optional JSON fact selection and deterministic code rendering, `POST /api/explain` SSE, level selection, claim highlights, a resumable hash-checked fetcher and the narration harness. Historical M0–M3 notes above describe those milestones at delivery; this section supersedes their deferred-narrator status. No database migration or migration-runner change was needed.

Set `NARRATOR_MODE=template` for a no-download setup. In model/hybrid mode an absent model, unsupported build, insufficient RAM, load failure or repeated server crash falls back to template narration with a reason. Stockfish is still needed for nonterminal engine evidence; missing Stockfish continues to leave board/FEN features available, and terminal positions can be explained without a search. The runtime is lazy, bound to an ephemeral **127.0.0.1** port, passed `--offline`, hash-checked against the manifest, stopped on idle/shutdown and restarted after one crash. Health reports narrator idle/loading/ready/template state and a failure reason. No position or imported text is sent off-machine. Only the explicit model-fetch script accesses model hosting.

The panel offers Explain this position, What is threatened, and Why was my move bad when a move exists. A level or position change cancels and clears stale narration. Claim hover/focus highlights squares/arrows. One stream per client is enforced with an optional `x-narration-client` identifier (the panel supplies a random ID; API callers without a header share the local default). Explain accepts the SPEC.md request fields and returns ordered `status` (when needed), `evidence`, `claims`, `token`, `postcheck`, `done` events; failures after headers are `error` events. The final mode is `model`, `hybrid` or `template`.

**Trust and spec decisions:**

- Verification lives in `server/facts/narration.ts`, exposed as a context to the narrator. Facts are recomputed from root/after-played/replayed-PV positions, never trusted because they appeared in a packet. Existing import boundaries remain intact. Engine rankings, probes and expected scores remain authoritative engine evidence rather than being judged by a model.
- Added typed `position_fact`, `played_move`, and `compare_moves` claims because the taxonomy lacks structural facts and summary/comparison assessments. These use recomputed facts, code classification and supplied engine scores. Principles are separately marked and never verified.
- Drafts are buffered until post-check, so rejected tokens never appear as a verified explanation. Upstream TTFT is measured separately from the later UI token emission. This chooses the trust rule over displaying unchecked prose live. Post-check validates surface SAN/squares/piece locations and some unsupported tactical terms; it is not a proof of arbitrary natural-language semantics. Only code-verified chips receive the verified label. Real-model quality remains gated by the harness.
- Question-specific selection covers best, played move, threat and comparison. Compare currently requires both requested legal moves among the top five engine lines; missing evidence returns a typed error instead of an invented comparison. Human-versus-engine HTTP requests require Maia (M7). Follow-up currently gives an explicitly evidence-limited summary; arbitrary user text is never sent to the model. Optional grammar-assisted classification/claim selection and extra follow-up searches are not enabled.
- Narration cache is bounded in memory, keyed by canonical packet JSON, level/type/comparison/question, model SHA, requested mode, prompt version and generation settings. A transient healthy-model template fallback is not cached. Current narration uses code-rendered facts with 120/220/300-word targets; optional selection is a single JSON request, with no free-text wrapper or English parser. Required facts are retained before optional additions.

### M4 verification and remaining acceptance

```sh
bun run typecheck
bun run test
NARRATOR_MODE=template bun run eval:narrator --fixture-packets
bun run models:fetch  # list only; no network or weights downloaded
```

The harness's real path uses **200 unique checked-in legal FEN/played-move cases** and real Stockfish, excluding engine time from narration metrics. The offline smoke path uses 15 synthetic M3 golden packets × three levels and cannot claim real acceptance. Its current result is **45/45 template outputs, claim precision 1.00, post-check flags 0%, top-fact coverage 100%, length compliance 100%**. The smoke command gates those four applicable metrics. Real runs additionally gate healthy-server template fallback = 0, warm upstream TTFT p95 <2 s, narration p95 <10 s, cold load <30 s, complete uncached evidence and telemetry. Coverage conservatively requires a rendered top-fact sentence, and the timing gate applies to all explanations rather than only 120-token ones.

Tests run the real pipeline against a scripted OpenAI-compatible loopback server and a fake llama-server subprocess: fragmented SSE, invalid/unknown JSON IDs, code-order fallback, crash/timeout fallback, abort/supersession, lazy startup, size/hash/build/RAM checks, idle stop, shutdown and crash limits. Template HTTP tests use fake Stockfish with no weights. These prove application behavior, not model intelligence or Stockfish quality.

**Real-model M4 acceptance is pending.** No file has been chosen and no model performance or real Stockfish claim is certified. [Candidate files, exact byte counts, licences, compatibility caveats and approval/run commands](../models/README.md) list all six planned files (28.303 GB total). No weights/software were downloaded or installed. Before acceptance, obtain approval for the candidate weights and any needed llama.cpp update, run real Stockfish smoke/determinism checks, load each candidate and retain a passing 200-case report. The installed b8110 supports the tested transport but lacks Gemma4 architecture; actual per-file minimum builds, RAM calibration, real generation latency and semantic quality are unmeasured.

Final M4 checks: **343 tests passed, 0 failed** across 22 files; typecheck, import/cycle checks, frontend bundle and `git diff --check` passed. The final full run includes the focus/hover correction and proxy isolation regression. Browser checks with fake Stockfish and no weights exercised first-request missing-model fallback and reason, advanced three-line narration, threat narration, clearing stale text on a move, played-move narration, level selection and claim hover/focus. Browser error capture was empty. Real doctor found llama-server b8110 and failed exactly for absent Stockfish and GGUF; the real harness exited nonzero with no acceptance result.

Model transport also fails closed when proxy environment variables are present on Bun 1.3.3; see the model notes. The proxy regression test proves both generation and lazy startup avoid any HTTP request in that case.


## Integrated M4, M5 and M8

The local integration branch starts at M8 `ff12743` (the documentation follow-up to `07a54a0`) and merges M4 `2bc89af` with real merge commit **`04e2fc0`**. It retains both parents without rebasing. Seven conflict files were resolved as follows:

| File | Resolution |
| --- | --- |
| `shared/types.ts`, `shared/schemas.ts` | Keep narration, game/review and deck contracts together; keep M4's runtime health states. |
| `server/http/routes.ts` | Register Analyze/explain, import/review, and deck APIs; share one narrator instance with review routes. |
| `server/index.ts` | Construct review jobs and the local narrator; close reviews, model runtime, engine pool and database on shutdown/startup failure. |
| `web/App.tsx` | Keep Analyze narration and claim highlights, plus Import/Review/Train navigation and routing. |
| `web/styles/layout.css` | Keep import/review, deck and narration styles. |
| `README.md` | Retain all milestone decisions/results and update the integrated feature status. |

No database migration changed: **005 upgrades v1→v2, then 007_deck upgrades v2→v3**. M4 has no migration. No dependencies, software, models or weights were installed/downloaded; local dependency directories remain ignored.

### Explain a stored review move

`POST /api/reviews/:id/explain` accepts exactly `{ply, level}` with a positive, one-based ply and `beginner`, `intermediate` or `advanced`. The ply must already have saved review analysis (404 otherwise); it can be explained while later plies are still reviewing. Requests cannot override the FEN, move or scores. The handler builds a fresh computed evidence packet from the saved before/after analyses and replayed position, then runs M4's claim selection, independent verification, post-check and narrator. It makes **no new engine search or probe**, so saved reviews remain explainable after Stockfish becomes unavailable. Existing matching stored probes can be reused; absent probes stay explicitly unrequested.

Best/good/only-move classifications select `why_good`; other classifications select `why_mistake`. Imported headers, comments and player names never enter the packet or prompt. Output uses the same SSE events, cache, level limits and model/hybrid/template fallback as `/api/explain`. Missing weights produce a reason and verified template output. Both routes share per-client supersession via `x-narration-client`, and disconnects abort generation. The existing panel now renders **Explain this move**, levels and verified chips in Review; changing ply/id/level aborts and clears stale narration. M8 card creation/grading is preserved; M6 Socratic game training remains deferred.

### Integration validation

- M8 baseline: **307 tests passed**. After merging M4: **409 tests passed**. Final with review-narration integration: **416 passed, 0 failed** across 32 files.
- `bun run typecheck`, import/cycle checks, the frontend browser build and `git diff --check` pass. The original M5 40-move/81-analysis acceptance and M8 withholding/deduplication/SM-2 tests remain green.
- Added six review HTTP tests using M4's fake-llama subprocess: stored-score/verified-claim use with the engine shut down, exclusion of imported prompt-injection text, missing-model template fallback, `why_good` selection, rejected model drafts, validation and shared cross-route cancellation. A UI test checks review-specific narration controls. Fixture additions only record test prompts and emit scripted invalid/stalled responses; they load no real model.
- Browser smoke with fake UCI and template narration: Analyze displayed a checked explanation and verified chips; Review imported the recorded 40-move PGN, showed live **8/80** progress through **80/80**, and explained the selected move; Make cards created **65** cards; Train withheld answers, graded `a3` as correct, revealed accepted moves and a **one-day** schedule, reduced the new-card allowance to **19**, and cleared the answer on Next card. The rendered training screenshot was inspected. No browser errors were captured.

These checks establish application integration. Real Stockfish quality/determinism/performance, real GGUF narration quality and M4's 200-case model acceptance still require the separately authorized real-runtime run.

## M6: Socratic guessing and verified reveal

Open **Guess from this position** in Analyze, **Guess from this mistake** on a reviewed mistake/blunder, or **Practise this card with hints** in the blunder deck. The separate `#/socratic` page hides engine analysis and narration while asking. Pick a legal move on the board or SAN selector, then confirm it. The first legal confirmed guess is locked, including across a scoring failure; retry scores the same move. New round/navigation clears hints, results and narration, and aborts pending requests.

Hints are code-only. They consume a server-owned ladder: **theme → cap 90**, **piece origin → cap 70**, **destination file → cap 50**; no hints gives cap **100**. The theme is grounded in independently verified check/fork/hanging/mate-threat evidence. With no supported concrete theme it is general advice explicitly marked **principle**, not a verified claim. Hint 2 highlights only the origin. Hint 3 supplies a file letter, never the full destination square. Full move-bearing claims, SAN/PV lines and evidence packets stay server-side before confirmation. The complete outgoing hint JSON is checked against the destination square; source and destination coordinates come from legal replay, not packet move metadata. Sanitized typed hint claims expose only the theme, origin or file and their verification status.

### M6 API

- `POST /api/socratic/start`: `{source:"board", fen}`, `{source:"review", reviewId, ply?}`, or `{source:"card", cardId?}`. Returns `{handleId, position, hintsUsed:0, scoreCap:100}` with a normal PositionView and no engine answer/evaluation/PV. Without a review ply, chooses the available mistake/blunder with largest loss (earliest ply breaks ties). Without a card ID, chooses the first eligible due card; explicit IDs must be among the current first 100 eligible due cards. Card practice does not grade or reschedule the M8 card. Terminal positions with no legal moves are rejected. Starting a board round requires no engine search; the first hint or guess prepares the answer.
- `POST /api/socratic/hint`: `{handleId}`. Returns `{level,text,highlight,scoreCap,claims}` for the next sequential hint. The server owns the count; no level/cap/hintsUsed override is accepted. Concurrent operations on one handle are rejected. Failed/aborted hint computation does not advance the ladder; after confirmation no more hints are allowed.
- `POST /api/socratic/guess`: `{handleId,move}`. A legal UCI guess is locked before analysis; an illegal guess does not lock it. Returns rank (1–5 or null/outside top five), mover-relative loss, classification, raw accuracy, rounded/capped score, hintsUsed, scoreCap, acceptance, guessed/best moves, lines and an explainRequest. Repeating the same confirmed guess returns the retained result; a different guess is rejected.
- `POST /api/socratic/explain`: exactly `{handleId,level}`. This additive reveal endpoint exists because the spec's JSON guess response cannot also be an SSE explanation. It rejects unrevealed rounds and client-supplied FEN/move/packet overrides, then sends the ordinary M4 narration SSE using the retained computed evidence. It performs no new engine search; reveal remains usable if the engine goes offline after scoring. The UI starts it automatically after a successful guess and restarts it when the narration level changes.

### M6 scoring and lifetime decisions

The answer search is exact **depth 18, MultiPV 5**, with one engine thread for deterministic evidence. A root null-move probe supplies verified threat themes when available; its existing in-check skip remains intact. For guesses in the top five, loss uses that same root MultiPV search's scores, so a later search cannot make line 1 lose points against itself or shift the 2-point boundary. A depth-18/MultiPV-5 search after the guessed move supplies refutation facts. Its score is used for an outside-top-five guess; a known candidate's original root-line score remains the scoring authority in its reveal packet. Classification and narration use that same assessment. Accepted answers are line 1 or loss **<=2** points, with `why_best` narration; other guesses use `why_mistake`.

Socratic scoring reuses the shared move-accuracy formula used by reviews: round the clamped accuracy, then cap it at 100/90/70/50 for 0/1/2/3 hints. Acceptance does not imply 100 points: an unhinted alternative exactly 2 points behind scores 91 and is accepted. Black's scores are flipped to the mover's perspective before comparison.

Rounds are temporary, unguessable UUID handles with a 30-minute idle expiry and a 256-handle bound per app instance. There is no background expiry timer. Expired handles return 404 and ask for a fresh round; a restart discards rounds. **No migration 008 or DB runner change was added; schema remains v3.** Existing review/deck persistence, daily card limits and scheduling are unchanged. M6 has its own frontend state module and does not modify the shared Analyze store.

### M6 verification

The requested integration head `7b84b1f` passed **416 tests** before editing. Tests cover all hint levels across the 15 golden packets (including check, mate, promotion and en passant), complete-public-payload destination withholding, forged fact text/move metadata, rounded accuracy/cap tables, accepted alternatives at 2 points and rejection at 2.1, both colours, outside-top-five scoring, illegal input, locked/retried guesses, concurrent requests, aborted searches, handle expiry, board/review/card sources, no scheduling writes, stale frontend responses and answer withholding. End-to-end reveal works at all three narration levels in template mode with no GGUF and after the fake engine is stopped. Fake llama-server tests verify the evidence/typed-claim prompt boundary and rejected-draft fallback; the model is never called for hints or before reveal.

Browser acceptance with fake UCI and no GGUF: started with no answer/evaluation/PV, used the 90/70/50 hint ladder (origin a2 and a-file, never destination a3 in a hint), confirmed scripted-best a3 and saw **Accepted · 50/100**, then automatic verified template narration. New round cleared the prior answer; unhinted e4 was **outside top 5, blunder, 25/100** with verified mistake/refutation narration. These scores are synthetic fixture inputs, not assessments of those opening moves. Browser error capture was empty. Real Stockfish strength/latency and real GGUF generation remain untested; no installs or downloads were performed.

Final M6 validation: **461 tests passed, 0 failed** across 35 files; typecheck, import/cycle checks, frontend browser build (no chessops in the bundle), and `git diff --check` passed. The reveal screenshot was inspected. All changes are local commits on `ao/stockfish/m6-socratic`; no push or PR.

## M7: optional human versus engine comparison

Set both `LC0_PATH` and `MAIA_WEIGHTS_DIR` to **already installed local files** to enable Maia. The service reads `maia-{1100,1300,1500,1700,1900}.pb.gz`, following Settings' 200-point steps. It offers only readable installed ratings, defaults to 1500 when present, and verifies lc0 v0.31.2+ and the `VerboseMoveStats`/`WeightsFile` UCI options before health reports availability. Unset configuration, a missing binary/weights or failed startup leaves `maia.available=false` with a diagnostic where relevant. The panel is hidden in that state and board/import/other engines remain usable. This section supersedes older deferred-Maia notes; no binary or model is bundled or fetched.

`GET /api/humanlike?fen=<strict-six-field-FEN>&rating=1500` returns `HumanLike {rating, moves: [{uci, san, prob}], flags, engineBest?, depth?}`. Rating defaults to 1500; unsupported ratings/unknown fields return 400, missing installed weights/lc0 return 503, invalid FEN returns 422. Probabilities are percentages **for choosing a move**, not chances of winning. Up to five moves are sorted by P, with UCI tie-breaks; `engineBest`/`depth` identify the exact Stockfish comparison search rather than borrowing a possibly deeper interactive cache result.

One lc0 process loads the selected rating once and is reused. Changing rating serializes behind active work and restarts that process with the selected file rather than retaining several networks/GPU allocations. Every search clears game state and sends `go nodes 1`. The wrapper disables ambient `lc0.config`, fixes policy temperature to 1 and noise/move-selection temperature to 0, and uses one thread. It reads every verbose P record, validates legal moves and SAN in the backend, handles lc0's internal king-to-rook castling labels, and requires **the full legal policy** before taking the top five. A missing/illegal/malformed/impossible-total record fails closed. Printed P values are rounded by lc0; totals within that rounding tolerance are normalized across the **full legal list**, and returned probabilities are floored to four decimals. The truncated top five are never rescaled to 100.

Policy cache entries live in a bounded per-service memory cache keyed by complete canonical FEN and rating. Aborted/invalid work is not cached. Stockfish uses its existing exact, cold-search cache for the configured default depth/MultiPV; `ENGINE_THREADS=1` is required. `hard_to_find` means the engine-best move has probability **strictly below 10%** in the complete policy, even if absent from the top five. `popular_mistake` means the top human move loses **at least 10 mover-relative expected-score percentage points** compared with the root; it always searches the resulting position, including moves outside the root MultiPV. Terminal positions return no moves/flags without searching lc0.

The panel renders rating selection, horizontal SAN probability bars, the comparison engine's first choice and plain-language flags. Position/rating changes, preview and unmount cancel superseded HTTP requests and discard stale data. The server serializes queued lc0 work; queued abort cannot stop somebody else's active search. Active abort sends `stop`, drains `bestmove`, and kills a nonresponsive child after 250 ms. Crashes/timeouts disable availability; a subsequent direct request can restart the child. Shutdown kills/settles active and queued work. `bun run doctor` now checks a complete legal-policy response for every installed supported rating instead of merely seeing a weight filename.

M4's `POST /api/explain` type `human_vs_engine` now attaches real computed humanlike evidence, analyses Maia's top move and uses a typed `human_move` claim checked against that evidence. Existing played-move/refutation claims explain the supplied engine assessment; no psychological reason for a human preference is invented. Other explanations remain unchanged; no prompt text or DB migration changed.

### M7 spike, decisions and real-runtime approval

The exact protocol assumption, version-pinned lc0 source references, unchanged numeric transcript provenance and synthetic fixture boundaries are documented in [the Maia fixture notes](../tests/fixtures/maia/README.md). The option name is **VerboseMoveStats** (`--verbose-move-stats`), and **P**, not visit counts/Q, supplies policy preference. The replayed real transcript is from lc0 v0.25.1 at 861 nodes with a non-Maia net; its format matches the inspected v0.31.2 formatter. It is not presented as an actual Maia nodes-1 acceptance run.

[The real-runtime approval checklist](../models/maia/README.md) lists the lc0 reference/candidate versions, macOS package size/licence, five exact weight byte counts (6,391,845 bytes total), pinned source/blob identities, licensing references and the real acceptance steps. No software, weights, dependencies or package bodies were installed/downloaded. Only reference source/docs/file metadata and an HTTP HEAD size response were read. No DB migration was needed: the schema remains v3, and neither M6 nor M7 adds a migration. Shared changes are additive contracts/route wiring and the one verified human-policy claim.

### M7 verification

Baseline integration head `7b84b1f`: **416 tests passed** before edits. M7 checks include a fake lc0 replaying the cited recorded stats; synthetic full-policy/rating/castling fixtures; strict 9.99/10.00 flag boundaries; White/Black after-move loss; top-five sum <=100; malformed/partial/illegal/invalid-total rejection; version/option/startup failures; crash/watchdog/ignored-stop handling; serialized rating switches; cached result isolation; queued/active cancellation and shutdown; HTTP validation/health/narration; hidden panel rendering and stale UI/rating/error handling.

Browser checks used **no configured lc0 and no Stockfish** to prove the real hidden-panel path and usable board, then temporary fake lc0/Stockfish to render five bars and both flags, switch 1500→1100, clear data in PV preview, and refresh SAN/flags on a move. The panel screenshot was inspected. The only captured browser error was the expected absent-Stockfish health 503 on the offline check. Real lc0/Maia policies, calibration, backend compatibility and timing, plus actual Stockfish flag quality, remain untested until the approved runtime run.

Final M7 validation: **443 tests passed, 0 failed** across 34 files; `bun run typecheck`, import/cycle checks, `git diff --check` and the frontend browser bundle pass. No chessops appears in the browser bundle.

</details>

## Viewport layout

Every board page (Analyze, Review, Guess, Blunder deck) uses one analysis-board frame inside a static `100dvh` viewport; the document never scrolls.

- **Board:** sized by the viewport height (viewport minus a slim header, the status bar and two compact player/game strips), so it is about 790px at 1440×900, 610px at 1280×720 and 490px at 1024×600. A slim evaluation bar runs the full board height with the number at its bottom. The [eval | board | tools] group is centred.
- **Tools column (360–440px, takes the spare width):** an engine header (on/off switch on Analyze, evaluation, depth, engine name), up to three one-line engine lines (on Analyze clicking a line plays its first move; elsewhere it draws the line), the move list as a two-column table with classification glyphs and inline comments, then the single-open tab strip, then a pinned control bar (first/previous/next/last, flip, ☰ menu). The move list is the flexible scroll region and keeps the current move in view; an open tab panel shares the column height with it (the list keeps at least 30%).
- **Tabs:** Explanation, Evidence, Threats, Human move and Position tools (SAN/UCI move input, material, FEN import, moves as text) on Analyze; Explanation, Accuracy & graph (click a point to jump), Critical moments and FEN & PGN on Review. Explanations page by whole sentences and fill the measured panel height; the level only sets the maximum per page. When the frame is narrower than 880px the tab strip falls back under the board and an open tab trades board height for a fixed-height panel.
- **Guess and Blunder deck** use the same frame; the tools column shows the quiz, hints and result instead of engine lines. The evaluation bar and engine header stay neutral and no engine lines are shown until the guess is confirmed or the card is graded; the Explanation tab only appears after the reveal.

Orientation is decided once per board context and never flips on a move: Analyze uses the saved preference (White by default), Review uses the reviewed player's colour, and quizzes put the side to move at the bottom. A manual flip (F or the Flip button) is remembered per context, including across reloads. A saved `auto` orientation from earlier versions migrates to White. Arrow keys step exactly one ply, even when held. Settings scrolls inside its preferences region. Desktop sizes from 1024×600 upward are supported; mobile polish remains a non-goal.
