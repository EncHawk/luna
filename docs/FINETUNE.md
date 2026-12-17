# Gemma 4 E2B concept selector on Kaggle

The current app ships **code-only coaching**. The base corpus is ready for later experiments; no further Gemma tuning is enabled now. A future model must beat code side by side and meet the latency bar in [BOARD-CONTEXT.md](BOARD-CONTEXT.md).

Code perceives chess concepts and writes every explanation. Training teaches the optional model to select/order existing fact IDs; it does not teach a model to invent chess prose. Targets are deterministic salience selections. JSON validity is not proof of better teaching, and code order remains the default.

The user has authorized a local dataset using repository CC0 opening lines, their engine-PV continuations and labelled authored concept fixtures. No scraped commentary is used. Training, packages and weight downloads happen **only on Kaggle**. The Mac runs the existing Bun/Stockfish code and optional installed local teacher only when authorized.

## Generate and inspect

Reserve the heavy slot before generation. Example first run:

```sh
bun finetune/generate.ts --out /path/to/finetune-gemma-concepts --work-dir /tmp/luna-concepts-resume --limit 800 --depth 18 --multipv 3 --pv-positions 2 --seed luna-concepts-v2 --stockfish /opt/homebrew/bin/stockfish
```

One Stockfish process uses one thread and 64 MB hash. `--limit` bounds **all non-benchmark positions**, including PV continuations; three levels yield up to 2,400 JSON examples, plus Rd2/pin/fork benchmarks. `--pv-positions 2` includes at most two replayed continuations per opening root, without recursive expansion. For a heat/time budget, `--movetime-ms 250` caps each search, including probes; requested depth and actual completed evidence depth are both retained. Time-limited fresh searches are not bitwise deterministic. `--limit 3000` is a larger future run, not required to start.

Resume with the same command and checkout. `--work-dir` holds atomic per-position checkpoints and the source plan; final train/val/test/benchmark JSONL, manifest, template-parity and coverage files go to `--out`. Changing options, source contents, prompt version or git SHA requires a new output/work directory. One writer owns a directory. Never point the optional `--games-db` at a live writable app database; it reads an explicitly provided consistent backup only.

Each example includes `messages`, request, exact evidence packet, `source`, `provenance`, `family`, `split` and `chatFormat`. It also stores `renderedExplanation` (code text, exact move refs and rendered IDs) and `conceptFacts` (verified concept IDs/data and per-level phrasing variants). These extra fields support a later prose-writing experiment; the current assistant target and notebook remain JSON selection only. Source tags for this corpus are `repo_opening`, `repo_pv` and `authored_fixture`. Authored examples are capped at 25% overall and have no engine scores until analyzed by the real evidence builder. Authored seeds live in `finetune/concept-fixtures.json`; legal king-placement variants retain the seed's board-checked concept, normal material and move legality. They are labelled curricula, never presented as historical games. No clock-only duplication is used.

Splits are a seeded 80/10/10 hash by opening ECO family or authored fixture family; derived PV positions inherit their opening family. Related bishop-diagonal and mating fixture seeds share a family. FEN keys ignore clocks and are globally deduplicated, and both the notebook and local evaluator reject cross-split family/FEN leakage. Benchmarks are excluded from every source set and held out separately. This is stronger than a FEN-only split, but similar strategic ideas can still occur in unrelated openings.

Inspect `coverage.json`: it reports distinct example counts per concept, level and phase, distinguishing **available candidates** from **actually rendered emphasis**. The goal is at least 30 examples for every required concept. Missing/rare concepts are listed honestly; neither a large total nor duplicated rows establishes coverage. Inspect source counts, split sizes and sample explanations before training.

## Selection contract

Prompt version `narrator.concept-selection.v2`, manifest schema `luna.concept-selection.v2`. `draftMessages`, the fact builder, salience ranker, renderer and `checkSelection` are shared with production. The assistant target is exactly `{"factIds":[...]}`: at most ten unique optional IDs, no extra fields. Production validates schema and ID membership only; it never parses model English. Required concepts/outcomes survive all selections, and key moments stay chronological. Word variation is deterministic code, not contradictory labels for one prompt.

An optional teacher is rejection-sampled only for training rows:

```sh
bun finetune/generate.ts --out /path/to/distilled --work-dir /tmp/luna-distilled-resume --limit 800 --teacher-url http://127.0.0.1:11434 --teacher-model gemma4:e2b --teacher-ollama
```

Teacher calls require their own authorized heavy slot. Native Ollama receives `think:false`, per-position `format` schema and 256 output tokens. OpenAI-compatible teachers receive `response_format.json_schema`, `reasoning_effort:"none"` and the same budget. Invalid IDs, extra English or reasoning fields are discarded. `TEACHER_API_KEY`, if needed for an explicitly chosen remote teacher, is never persisted. A remote teacher sends the evidence off-machine; local Ollama is the intended option. The generator never downloads/starts/stops a teacher or manages its daemon. The first corpus uses **no teacher**.

## Kaggle steps

1. Create a private Kaggle Dataset and upload `train.jsonl`, `val.jsonl`, `test.jsonl`, `benchmarks.jsonl`, `manifest.json`, `coverage.json` and `template-parity.json`. Keep checkpoints/work files local.
2. Import [kaggle_gemma4_lora.ipynb](../finetune/kaggle_gemma4_lora.ipynb), or use the equivalent `.py`. Choose one T4 or P100 GPU, Internet on, and output saving on. Set `DATA_DIR` to the attached input path.
3. Keep `MODEL_ID="google/gemma-4-E2B-it"`. If Hugging Face requires access, obtain it yourself and add read-only `HF_TOKEN` as a Kaggle secret; do not paste it into cells or outputs. The recipe refuses to execute outside Kaggle.
4. Run cells. Pinned Transformers 5.10.1, TRL 1.0.0 and PEFT 0.19.0 support the Gemma path; bitsandbytes provides NF4 QLoRA. The base, embedding tables and multimodal components are frozen. Rank-16 adapters target the seven text attention/MLP projections. FP16/SDPA avoids a BF16 or FlashAttention requirement on older GPUs. The approach follows [Gemma's official QLoRA guide](https://gemma.ai/tuning/qlora/).
5. Verify chat-template assertions **before training**. Both messages and text-only no-thinking Gemma formatting must match the tokenizer exactly. Gemma 4 uses its own turn markers, not LFM ChatML. The original tokenizer/template is retained for GGUF. See [canonical Gemma formatting](https://gemma.ai/get-started/prompt-formatting/).
6. Defaults: batch one, accumulate 16, learning rate 1e-4, rank 16/alpha 32, 5% dropout/warmup, gradient checkpointing, two epochs/400-step and three-hour training caps. Only the final assistant JSON/turn-stop tokens receive loss. A custom loss requests logits for completion positions only, avoiding a full 8192-by-vocabulary tensor. Rows exceeding the 8192-token context are explicitly dropped/count-reported; non-empty train/val/test are required. Inspect validation loss and stop if it rises.
7. Test generation saves raw `generations.jsonl` for the first 100 held-out rows plus every benchmark, at 256 tokens with thinking disabled. HF generation is unconstrained; score it locally before calling it valid.
8. Export releases the quantized GPU base, reloads a fresh FP16 CPU base, merges the adapter, preserves the template and converts/quantizes to `luna-gemma4-concepts-Q4_K_M.gguf`. It also saves the LoRA adapter, `Modelfile`, license/notices, provenance and logs. Conversion runs in a separate Kaggle environment and checks pinned llama.cpp for Gemma4 support. Only export outputs remain in `/kaggle/working/luna-output`, with a 19 GB guard under the 20 GB output budget.
9. Save Version with output and download that directory. There is no automatic Hub upload or publishing.

This recipe has **not been executed on Kaggle**. PLE/embedding tables make E2B larger than its effective parameter label; memory and package assertions are safeguards, not measured T4/P100 success. Installation, test generation and CPU export consume additional session time beyond the training cap. If memory is insufficient, inspect lengths/drops or use a larger authorized Kaggle GPU; do not silently truncate evidence or claim parity. [Gemma's tuning guidance](https://gemma.ai/tuning/best-practices/) describes its architecture and freezing requirements.

## Evaluate downloaded outputs

No model/engine is started for offline scoring:

```sh
bun finetune/evaluate.ts --data /path/to/finetune-gemma-concepts --generations /path/to/luna-output/generations.jsonl --limit 100 --out /tmp/luna-gemma-score
```

The scorer joins exact IDs, rejects missing/failed/duplicate/unknown responses, checks prompt/target parity and family/FEN leakage, and records JSON validity, rejection reasons, latency, selected IDs and rendered text in `report.json`. GPU latency is not directly comparable with Mac CPU latency. Validation loss or JSON validity alone does not establish teaching quality.

For a local GGUF comparison, reserve the heavy slot:

```sh
bun finetune/evaluate.ts --data /path/to/finetune-gemma-concepts --model /path/to/luna-gemma4-concepts-Q4_K_M.gguf --limit 100 --threads 1 --gpu-layers 0 --out /tmp/luna-gemma-gguf-score
```

This starts its own offline llama-server on a free loopback port, verifies `/apply-template` against the Gemma no-thinking oracle, makes one schema-constrained request per row and closes its process in `finally`, including interruption. `--limit 0` evaluates only benchmarks. It never manages Ollama. Historical free-text accept rates (LFM350M 0/3, LFM1.2B 0/3, Gemma thinking-off 2/3) used the retired English verifier and are **not comparable** to JSON validity. Compare code-only and selected explanations with the same stored evidence.

## Import after evaluation

Luna → Settings → Narrator models → Import a local GGUF → choose the downloaded Q4_K_M file → Reference or Copy → Import local model → activate. Select **Optional model fact selection**, then hover highlighted moves in a held-out lesson. Code order remains available and writes the same terminology without a model. For an explicit Ollama import instead, the exported Modelfile can create a separate model on the user's machine; do not overwrite the existing `gemma4:e2b`. The app's built-in Ollama provider currently names that installed base; use the GGUF/llama-server provider for the trained model.

## Licenses and provenance

- Gemma 4 E2B weights: [Apache 2.0, as stated in Google's model card](https://huggingface.co/google/gemma-4-E2B-it). Preserve the license, applicable notices and mark modifications; the notebook includes them with adapter/GGUF output. Model weights and source datasets retain separate rights.
- CC0 opening data: pinned source and legal text in [vendor/chess-openings/SOURCE.md](../vendor/chess-openings/SOURCE.md). No Lichess code, CSS or assets are copied.
- Authored fixture/prose/selection targets: authored in this repository, board checked and separately engine analyzed. No GameKnot/forum/book commentary or relabelled scraped dataset is used.
- Stockfish is separately installed and accessed by UCI. The corpus contains analysis output, not GPL source or engine binaries. [GNU's output FAQ](https://www.gnu.org/licenses/gpl-faq.html#GPLOutput) explains that program output is not automatically GPL; this recipe copies no Stockfish GPL code.

Focused checks cover concept predicates, false near misses, delta terminology, deterministic salience/targets, exact refs, family/FEN holdout, rejection scoring, temporary writes and notebook/chat parity. Actual training quality, Kaggle execution and import of a trained model remain user-run validation steps.

# Gemma 4 E4B Insights model (Maia + Stockfish -> coach prose)

A second, separate recipe for the Insights tab. Maia (lc0, `go nodes 1`) and Stockfish are the "encoder": they run at analysis time and their output is rendered as a short text brief. The fine-tuned Gemma 4 E4B turns that brief into a 50-130 word coaching paragraph. There is no neural fusion, so the result stays a normal GGUF for the existing Ollama/llama.cpp runtime. The code narrator stays the default: this model ships only if local p50 latency is under 2 s and it beats the code output.

## Data

Lichess puzzle database (CC0), in two samples. The phase sample is stratified by opening, middlegame and endgame (700 each by default). The theme sample gives each of 47 fundamental ideas at least `--per-theme` puzzles with no difficulty cap: tactics such as attraction, deflection, fork, pin and skewer, the named mates, and rook, pawn, bishop, knight and queen endgames. A rare theme the CSV cannot fill is reported as `short` in `plan-themes.json`. A puzzle row's FEN is before the opponent's setup move; the generator plays `Moves[0]` and uses the resulting position. Themes and the solution are kept as row metadata only. They never reach the prompt, because the app has neither at runtime.

```sh
mkdir -p dataset/puzzles
curl -fL -C - -o dataset/puzzles/lichess_db_puzzle.csv.zst https://database.lichess.org/lichess_db_puzzle.csv.zst
zstd -d dataset/puzzles/lichess_db_puzzle.csv.zst   # any complete prefix of the CSV also works
```

## Generate

Phase 1, local engines only (no API calls, resumable per puzzle). Depth defaults to `DEFAULT_DEPTH` from `.env`. The phase sample spreads Maia ratings over the installed nets (1100-1900). The theme sample coaches at 1700-2400; above 1900 there is no human data, so those prompts have no "what players choose" section and the checker rejects any popularity or "hard to find" claim. Keep `--engines` low on a laptop: each engine is one Stockfish plus one lc0 process.

```sh
bun finetune/insights/generate.ts features --puzzles dataset/puzzles/lichess_db_puzzle.csv --out dataset --per-phase 700 --engines 2
bun finetune/insights/generate.ts themes --puzzles dataset/puzzles/lichess_db_puzzle.csv --out dataset --per-theme 30 --engines 2
bun finetune/insights/generate.ts preview --out dataset --n 5      # inspect prompts before spending anything
```

Phase 2, local teacher (default; no API key): a Claude Code Sonnet subagent writes the drafts in `dataset/teacher/`. `prompts` writes batches of 50 prompts that contain only what the student will see. The subagent follows `dataset/teacher/README.md`: it writes `batch-NNN.drafts.jsonl`, runs `check` and rewrites its rejections, for up to 3 rounds. `assemble` re-runs the checker on every draft and builds the splits.

```sh
bun finetune/insights/generate.ts prompts                       # appends dataset/teacher/batch-NNN.prompts.jsonl for unbatched puzzles
bun finetune/insights/generate.ts check --batch batch-001       # used by the subagent
bun finetune/insights/generate.ts assemble                      # dataset/train|val|test.jsonl + manifest.json
```

Phase 2, API alternative: the teacher (Claude Sonnet 5.5 via the Anthropic SDK; billed per token; resumable per puzzle). Credentials: `ant auth login`, or set `ANTHROPIC_API_KEY`. Try `--limit 20` first and read `drafts/` and `rejected.jsonl`.

```sh
bun finetune/insights/generate.ts teach --out dataset --limit 20
bun finetune/insights/generate.ts teach --out dataset               # the rest; accepted drafts are reused
```

The teacher sees exactly the student's prompt. Every draft must pass `finetune/insights/check.ts`, a hardcoded checker with these rules:

- **Moves:** every SAN must be in the engine lines, Maia's candidates, the previous move, the threat line or a board note, and the best move must be named.
- **Squares and pieces:** every square and every "knight on f4" placement must exist in the position or along the lines.
- **Claims:** "White is winning" and "equal" claims must match the score of the position, or of the alternative named in the same sentence. Mate needs a mating line. "Most players" must name Maia's top move. "Hard to find" needs Maia evidence.
- **Style:** 40-160 words. No percentages, eval numbers, move numbers, markdown, or mention of engines or Maia.

A rejected draft is sent back with the reasons, up to `--attempts` (3) tries. Only accepted drafts become rows. Server-side refusal fallback is on (`fallbacks: "default"`).

Outputs in `--out`: `train/val/test.jsonl` (FEN-keyed 80/10/10 split), `manifest.json` (`luna.insights.v1`, counts, rating and theme coverage, USD estimate), `template-parity.json` and `rejected.jsonl`.

## Kaggle and evaluation

Upload the output folder as a private Kaggle Dataset named `luna-insights` and run `finetune/kaggle_gemma4_insights.py` on a T4 or P100. It has the same guards as the E2B recipe: Kaggle-only, template parity, FEN leakage check, completion-only loss and Q4_K_M GGUF export. Then score the held-out generations with the same checker:

```sh
bun finetune/insights/evaluate.ts --dataset dataset --generations luna-output/generations.jsonl
```
