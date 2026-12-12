# Code-rendered coaching

Code writes all explanation text. No model English enters the explanation, and the English/board grammar has been deleted. `NARRATOR_MODE=template` (Settings: **Code order**) is the default and does not start a model. Existing explicitly saved model/hybrid preferences opt into the same JSON-only fact selector; legacy hybrid does not have a wrapper path.

## Shared renderer contract

The live recovery entry point is `renderCode(verificationContext(packet), request).rendered`. To reproduce a dataset target, call `verificationContext(packet).coachingPlan(request)` to build a `CoachingPlan`, then `renderCoachingPlan(plan, selection?)` from `server/narrator/render.ts`. It returns `{text, moveRefs, factIds}`. Omitting selection uses `codeSelection(plan)`. The plan must come from the trusted builder, not client/model input. Analyze, Review and Prep Studio use this renderer; Prep alternatives restrict their evidence to the selected PV.

`shared/coaching.ts` defines each fact's ID, kind, section, priority, required flag, structured data and deterministic phrasing variants. The builder in `server/facts/coach-plan.ts` independently replays legal UCI evidence, recomputes SAN and board observations, and ignores packet fact prose/SAN labels/material arrays. Engine scores and probe identities remain supplied engine evidence. It does not infer hidden intent or per-ply evaluation changes.

Sections remain in this order: played/best move and immediate effect; important replies; resulting board; alternative and its key moments/result; grounded takeaway. Required introductions, the most important available key moment in each line, material outcomes, supplied large score changes and takeaway cannot be dropped by the selector. Optional key moments are selected by priority and displayed chronologically. Endpoint observations share the immediately preceding endpoint scope. Optional facts fit within the remaining word budget after required facts are reserved.

| Level | Look-ahead | Word target | Rendering |
| --- | ---: | ---: | --- |
| Beginner | 3 total plies | 120 | Short 2–3 reply walkthrough and comparison |
| Intermediate | 8 plies | 220 | Key moments and endpoint, no per-ply move list |
| Advanced | 12 plies | 300 | Key moments, endpoint structure and shorter alternative |

Intermediate/advanced refutation counts start after the played move; their endpoint also includes it. Beginner uses three total plies (two replies after a played move). Shorter supplied lines stay shorter. Hover refs retain the complete supplied continuation, even when only selected key moments are written. Every move-bearing render fragment carries its own replayed FEN, SAN and suffix; UTF-16 offsets are written as text is assembled. No prose token parser is needed by this pipeline. Existing hover/focus behavior and Read auto-trigger remain available; no speech/TTS is used.

## Before/after chess concepts

`server/facts/concepts.ts` exposes `conceptsAt(position, extraDetectors?)` and `conceptDeltas(before, move, extraDetectors?, snapshot?)`. The same pure snapshot contract accepts future detectors. Changes carry kind, side, affected squares, structured data, weight, gains/loses/keeps and newness. Normalized keys prevent an unchanged file or diagonal being called newly created on every move. Pawn properties that persist while a pawn advances are not recreated. Existing tactical modules are reused, including a move-filtered `moveTactics` path.

Introductions lead with the most relevant gained concept: an open/semi-open file, fianchetto/long diagonal, battery, outpost, development, central control, castling, luft or pawn transformation. A file opening for a stationary rook is worded differently from moving a rook onto a file. King-shield/luft descriptions apply to wing king positions rather than misdescribing a normal central pawn opening. Beginner terms include short definitions; intermediate/advanced use the terminology directly. Only concepts reached by the supplied PV within the horizon can appear as later plans; the renderer says the line reaches that move, not that it proves speculative intent.

Salience is concept weight × relevance to the actual mover × newness, discounted by PV distance. The same resulting priority drives default code order and JSON-selection candidates. Primary concepts become the required move idea; optional selection adds emphasis. Structured data records the concept kind/change so dataset coverage does not have to parse English.

Prep Studio's IQP, hanging-pawn, Carlsbad, Maroczy, hedgehog and locked-chain predicates were extracted into `server/facts/formations.ts`; Prep insights and concept snapshots both call that helper. Pattern names describe board formations, not opening history. No second copy of those predicates is maintained.

Geometric control/outposts use the current pawn layout and do not promise immunity to every future pawn capture. Backward pawns require adjacent friendly pawns ahead and an enemy-pawn-controlled advance. Sole defence of multiple attacked pieces is described as a **potential overload**, not proof of a forced tactical win. Back-rank mate requires an actual legal mating move. The corpus coverage table reports absent/rare concepts honestly.

## Facts and limits

Key moments include captures, checks/mate, promotion, a moved piece escaping an attack, attacks created, actual one-legal-move positions and supplied threat probes. Large root-to-played expected-score changes are reported only from engine evidence; endpoint material changes are recomputed, not called evaluation swings. A geometric attack is not a claim that a capture wins material.

Endpoint facts include material balance/change, check/terminal status, SEE-based hanging pieces, trapped pieces under the existing material-safe-escape definition, attacked pieces, king-zone attackers/pawn shield, passed/isolated/doubled pawns, rook files/seventh rank, knight outposts and undeveloped minor pieces. These are precise observations, not claims of forced wins, general king safety or optimal plans. Only facts available at that replayed endpoint are candidates. A missed-capture takeaway requires the same capturable piece to escape on the immediate reply.

History is validated independently: a supplied previous move must replay to the exact root FEN. Bare FENs cannot reveal history and remain unknown. The existing board-context diagnostic helper can inspect root/end boards; JSON selection consumes the structured fact inventory instead of an English script.

## Optional JSON selector

`draftMessages` is the shared message builder; prompt version is `narrator.concept-selection.v2`. The response is exactly `{"factIds":["optional.ID",...]}`: at most ten unique IDs from that plan's optional inventory, no extra fields. `checkSelection` checks JSON schema and membership only. It never interprets English. Empty selection is valid; it keeps all required explanation facts. Section caps, chronology and word budget may omit selected optional facts; metrics expose the actual rendered IDs.

There is one generation attempt, at most 256 content tokens, and a 15-second generation timeout. Failure immediately uses code order. All token SSE events contain only rendered code text, emitted after selection validation; raw JSON/model failures are never streamed as explanation text. `postcheck` remains an SSE compatibility event for this trusted construction path, not an English-parser verdict.

Ollama uses the installed `gemma4:e2b` via native `/api/chat` with `think:false` and `format: <per-position JSON schema>`. llama-server uses OpenAI-compatible `response_format.json_schema`. Both keep the same independent membership check. Automatic provider discovery is read-only `/api/tags`; no model downloads or daemon lifecycle changes occur. Generation stays on loopback, uses an 8192-token minimum Ollama context and a two-minute keep-alive. Cancellation aborts only owned requests. Settings can explicitly choose GGUF or Ollama; code-only mode starts neither.

Model selection is off by default. JSON validity is not evidence of better teaching. Compare output with code ordering before enabling it or training a selector. Script-copy ratio is exact matching output sentences divided by output sentence count, against the code-order text. All text intentionally comes from code variants, so high overlap is expected; this metric no longer measures a model's prose originality.

## Recovery and local gap collection

The shipped default is **code-only**. `renderCode(context, request)` wraps the fact builder and renderer. No detected concept, a builder/render error, empty output or required sections exceeding the level budget switches to an independent short renderer. It uses legal replay and supplied engine scores only: the played move and expected-score change when available, a short reply line, the engine's preferred move, its expected score and main line. Missing/terminal evidence gets an explicit truthful message. No model is started for recovery. Raw `renderCoachingPlan` remains the reproducible dataset renderer.

Each detector family runs transactionally: an exception discards that family's partial observations, retains independent concepts and reports its name. Before/after snapshots discard a failed detector on both boards, preventing a failure from inventing a gained/lost concept. Endpoint hanging, trapped, king-safety and pawn-structure detectors are isolated too. Diagnostics do not enter explanation prose.

For every live narrator recovery or empty-concept case, and each isolated detector failure, the server appends a JSONL gap row beside its app database: `narration-gaps.jsonl`. Rows contain timestamp, FEN, played/requested/best move, level, reason and detector name when applicable. Repeated requests, including cache hits, are recorded. Optional selector validation failures are recorded too. No network is used; direct library/test callers do not write a log unless supplied a sink. In-memory database runs omit the file sink. Disk-write errors cannot prevent an explanation.

**Settings → Export coaching gaps** downloads the log through `GET /api/narration/gaps`, as an attachment with no caching. The endpoint takes no path parameter, returns an empty file before any gaps, and does not delete the local original. These private positions are candidates for a later Gemma writer training set, not automatic uploads.

## Measured result and future Gemma bar

On eight sequential real-Stockfish fixtures with installed `gemma4:e2b`, JSON selection was valid in **7/8** attempts. One repeated ID was correctly rejected. Median explanation latency was **24.7 ms code-only versus 9,984 ms selected** (about 405×); six final texts were identical. No teaching improvement was established. The user chose code-only now; no further Gemma tuning is part of this change.

Any later Gemma writer/selector must achieve **p50 below 2 seconds and p95 below 4 seconds on this Mac**, and beat the code explanations in a side-by-side comparison. Otherwise it stays off. JSON validity alone does not meet that bar.

## Dataset and validation

The base corpus was generated from commit `34b1da8`, before the live recovery guard: 800 positions, 2,400 main rows plus three reserved benchmarks. It stores JSON targets, the corresponding code-rendered explanation/refs and concept IDs/data/per-level phrasing. Sources are 603 repository-opening rows, 1,200 repository-PV rows and 597 authored-fixture rows (24.875%, under the 25% cap). All 39 required concept kinds have at least 30 candidate rows; coverage reports selectable versus emphasized counts separately. No shortfalls were hidden. Family/opening groups and FENs do not cross splits.

The independent frozen-corpus audit passed all 2,403 rows: strict JSON membership, text/phrasing/ref parity, legal move slices and family/FEN holdout. Stockfish ran sequentially with one thread, 64 MB hash and 250 ms per search, requested depth 18/MultiPV 3. Completed depth varied by position; high depths on solved/trivial positions do not imply equivalent deep analysis of complex middlegames. No teacher outputs or training were used. The corpus is a base for a future writer experiment; it does not enable Gemma in the app.

Focused tests cover schema/ID rejection, deterministic targets, forged packet text/SAN, endpoint material, exact move refs, code streaming/cache, cancellation, Prep integration, notebook/runtime template parity and deliberate recovery/logging failures. The final full suite passed **823 tests, 0 failures**, across 67 files (9,351 assertions); typecheck and import/cycle checks passed. The 25 focused narrator HTTP tests include the export route, and 11 recovery tests deliberately exercise failures. No local training, downloads or package installation occurs.
