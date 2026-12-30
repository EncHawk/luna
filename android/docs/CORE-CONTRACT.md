# `:core` contract for the ports

> **2026-12-24:** the app now runs Luna through `llama-server` and uses the internet for the model download and game import. Where this document describes the template/hybrid narrator, JNI llama.cpp or "no INTERNET", it is history; see [README](../README.md).

luna-14 owns the names and signatures in `:core` (`app.luna.chess.core`). This page maps each need in SPEC-ANDROID §2.1.1 to the member that covers it. Real implementations replace the fakes in `AppContainer` and change no screen. `ContractTest` (in `:core`) runs these behaviours against the fakes, so a port can run the same assertions against its own class.

## Interfaces

| §2.1.1 need | Covered by |
| --- | --- |
| **ChessGame** | |
| Strict and tolerant FEN import, canonical FEN, warnings, a named error reason | `parseFen(input, strict = false)`. It returns `FenResult.Ok(fen, warnings, warningCodes)` or `FenResult.Error(message, code)`. The codes are the desktop `FenError`/`FenWarning` strings in `FenCodes` (`field_count`, `bad_castling`, `removed_castling`, …) |
| Legal moves with `uci`/`san`/flags/captured piece | `PositionView.legalMoves: List<Move>`. `Move` has `uci`, `san`, `from`, `to`, `promotion`, `capture`, `captured: PieceType?`, `check`, `mate` and `castle` |
| `play(uci)` | `play(fen, uci): PositionView?` (null when illegal) |
| Status (check, mate, stalemate, insufficient material, fifty-move) | `PositionView.inCheck` and `PositionView.status: GameStatus` |
| Board as 8 rank strings | `PositionView.ranks` (derived from the FEN; `board: List<Piece?>` is also there) |
| PGN import: plies, and the first game as a tree with side lines, comments and NAGs | `parsePgn(pgn)` gives headers and the mainline. `tree.PgnImporter.import(pgn, chessGame)` gives the full `MoveTree`, and it needs only this interface |
| Tree edits and PGN export | `tree.MoveTree` (pure Kotlin, already in `:core`): `add`, `promote`, `deleteFrom`, `withComment`, `toggleNag` and `toPgn` |
| **EngineAnalysis** | |
| `analyze` as a Flow of progressive updates ending in a final result. Cancelling sends `stop` | `analyze(fen, depth, multiPv): Flow<AnalysisUpdate>`. The last update has `final = true`. Cancelling the collector stops the search |
| Lines with SAN PVs, a White-POV score with WDL, nps | `AnalysisUpdate(depth, lines, nps, terminal, final)`. `Line.pvSan`/`pvUci`. `Score(cp, mate, wdl: Wdl?)` with per-mille W/D/L |
| Threat probe for the side to move | `threat(fen): ThreatProbe` |
| Engine health (name, version, state, busy) | `status: StateFlow<EngineStatus>` with `name`, `version`, `state`, `busy`, `poolSize`, `depth` and `error` |
| Play: `bestMove(fen, strength)` with `UCI_Elo` 1320–3190 or `Skill Level` 0–20 and `go movetime` | `bestMove(fen, PlayStrength, history)`. `PlayStrength(label, elo?, skill?, movetimeMs, maia?)` validates the ranges. `PlayStrength.LADDER` holds every opponent (settings store the index, so only append) and `PlayStrength.GROUPS` is the order in the Play selector. With `maia` set the move comes from `MaiaPlayer`, and `history` (earlier FENs, oldest first) feeds the network |
| (Maia move probabilities, v1 dropped by D8) | `humanMoves(fen, rating)`. Report `maiaAvailable = false`; the screens then hide the section |
| **Narrator** | |
| `explain(request)` as a Flow of `status`, `evidence`, `claims`, `token`, `postcheck`, `done` (with the mode used) | `NarrationEvent.Status`, `Evidence(packet)`, `Claims`, `Token`, `PostCheck(passed, coverage, flagged)`, `Done(text, mode, reason)` and `Error` |
| Request = FEN, question type, optional move or two moves, level | `ExplainRequest(fen, type, level, playedUci, secondUci, reviewId, ply, socraticHandle, rating)` |
| Model state (none, loading, ready, template + reason) as a StateFlow | `status: StateFlow<NarratorStatus>` with `state: NarratorState` (`NONE`, `LOADING`, `READY`, `TEMPLATE`, `ERROR`) and `reason` |
| **ReviewRepository** | |
| Start a review (depth, multipv, side) as a Flow of progress and per-ply results | `startReview(gameId, ReviewOptions(depth, multiPv, side))` returns the id. `review(id): Flow<Review>` emits as plies finish |
| Resume after process death | `review(id)` resumes a review that was queued or running when it is collected again |
| Cancel; list and get with accuracy and per-class counts | `cancelReview(id)`, `getReview(id)`, `games` (each `GameSummary.reviewId`), `Review.accuracyWhite/Black`, `Review.counts` |
| **DeckRepository** | |
| Cards from a finished review, deduplicated by FEN | `makeCardsFromReview(reviewId): MakeCardsResult(created, skipped)` |
| Due list with answers withheld | `dueCards()` (`Card` has no answer field) |
| Grade (move, ms, hints) → correct, answer, new schedule | `grade(cardId, uci, elapsedMs, hintsUsed): CardGrade(correct, bestMove, accepted, playedMove, nextDueMillis, intervalDays)` |
| Stats by tag and phase | `stats: StateFlow<DeckStats>` (`byTag`, `byPhase`, `recurringPattern`) |
| **SettingsStore** | |
| Every desktop key and range, the phone keys from §3.7, partial update | `Settings` holds every desktop key plus `engineThreads` (1–4), `engineHashMb` (16–128), `narratorIdleMinutes` (1–30), `quickReview` and `playLevel`. `update { it.copy(…) }` is the partial update, and implementations store `transform(old).clamped()` |

## Proposed additions: decisions

| Proposal | Decision |
| --- | --- |
| `SocraticTrainer` (start, hint, guess, reveal) | **Exists as `SocraticCoach`**: `start(SocraticSource)`, `hint(handle)` and `guess(handle, uci)`. `guess` returns the reveal (rank, loss, classification, score, best move, lines) in one call. Score caps match the desktop's `[100, 90, 70, 50]` |
| `GameLibrary` | **Folded into `ReviewRepository`**: `games`, `importPgn` (paste, SAF file, share sheet), `game(id)` and `deleteGame(id)` |
| `ModelStore` | **Added** as its own interface (the `:llm` side): `models: StateFlow<ModelLibrary>`, `refresh`, `runActiveModel`, `activate`, `acceptLicense`, `delete`, `verify` and `importLocal(uri, displayName)`. `NarratorModel` gains `verification`, `ramNeededBytes` and `licenseAccepted`. `ModelLibrary` gains `ramAvailableBytes` and `fits(model)`. The download members stay for desktop parity behind `Feature.NETWORK` and may throw `UnsupportedOperationException` on the phone |
| `EvidenceSource` | **Kept in `Narrator`** as `evidence(fen)`, and also streamed as `NarrationEvent.Evidence` |
| `FeatureGate` | **Added**: `FeatureGate.isEnabled(Feature)` with `AllEnabled` and `PhoneV1Features`. The features are `MODEL_NARRATION`, `DEEP_REVIEW`, `LARGE_DECK`, `UNLIMITED_SOCRATIC`, `NETWORK` and `HUMAN_MOVES`. Only `AppContainer` and ViewModel entry points read it |

## Wiring

`AppContainer` (`:app`, `di/AppContainer.kt`) exposes `chess`, `engine`, `narrator`, `models`, `reviews`, `deck`, `settings`, `socratic`, `features` and `inbox`. Replace one fake binding per integration milestone.

## I1: `ChessGame` on `:coach`

`app.luna.chess.integration.CoachChessGame` (in `:app`, so `:coach` keeps no dependency on `:core`) maps the `:coach` `Position` onto the `:core` types:

| `ChessGame` | `:coach` |
| --- | --- |
| `parseFen(input)` | `Position.importFen(input)`. Warnings keep their desktop codes |
| `parseFen(input, strict = true)` | `Position.fromStrictFen(input)`. `FenError.reason` becomes `FenResult.Error.code` |
| `play(fen, uci)` | `Position.fromStrictFen(fen).play(uci)`. `illegal_move` becomes `null`, and a broken FEN throws `IllegalArgumentException` |
| `view(fen)` | `Position.fromFen(fen).view()` data, mapped to the `:core` `PositionView` and kept in an LRU cache |
| `parsePgn` | `Pgn.parsePgnText(pgn).first()`: the desktop game import (seven-tag defaults, side lines skipped, `[FEN]` needs `[SetUp "1"]`, complete-SAN guard, 1 MB). `LunaError` messages become `PgnResult.Error` |
| `importPgnTree` (new, A3) | `PgnTrees.parsePgnTree(pgn)`, rebuilt as a `:core` `tree.MoveTree`: side lines, comments, the first move-quality NAG (1–6; other codes have no UI), the node/depth/1 MB limits, and warnings such as "Loaded the first of N games" |
| `opening(sanLine)` | Replays the SAN line on `Position`, then `Openings.deepestOpening` over the bundled CC0 table (3,865 positions, byte-identical to the desktop). Keyed by position, so transpositions are named. A missing table returns `null` (desktop `available: false`). Scrubbing reuses the previous line's common prefix |

`ChessGame.importPgnTree` is an additive `:core` method. Its default is `tree.PgnImporter.import(pgn, this)`, so the fake and any other `ChessGame` keep working unchanged. `PgnImport.Ok` gained `warnings` (default empty), and Analyze's `loadPgn` now calls `chess.importPgnTree` and shows those warnings. The fake review, deck and Socratic services still read PGN through their own `FakeChessGame` until the real repositories replace them.

`LunaApplication` binds `ChessBinding.COACH`. `ChessBinding.FAKE` (the `FakeAppContainer` default, used by previews and most tests) keeps the fake rules as the fallback. `CoachChessGameTest` checks legal moves, SAN, board, status and material against the perft-checked fake on 8 positions, plus the FEN codes, `play`, the desktop PGN game import, the PGN tree (side lines, comments, NAGs, warnings), the bundled opening names (including a transposition and the prefix reuse) and an Analyze flow on the coach binding.
