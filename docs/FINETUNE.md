# Train Luna's walkthrough writer on Kaggle

This recipe teaches **formatting and selection of independently verified evidence**, not chess judgement. Stockfish and the app’s shared board-checked verifier remain the authority. No training, package installation or model download is needed on the Mac. Kaggle performs training and export; the local steps use the repo's existing Bun dependencies, installed Stockfish and, when evaluating GGUF, installed llama-server.

Use `finetune/kaggle_lfm2_lora.ipynb` or the equivalent `finetune/kaggle_lfm2_lora.py`. The backend is **TRL + PEFT** with ordinary FP16 LoRA, no Unsloth, bitsandbytes, custom CUDA or FlashAttention dependency. LiquidAI provides a [TRL fine-tuning example](https://huggingface.co/LiquidAI/LFM2-350M#-how-to-fine-tune-lfm2), and Transformers supports the [LFM2 architecture](https://huggingface.co/docs/transformers/model_doc/lfm2). The recipe pins Transformers 4.57.3, TRL 0.24.0 and PEFT 0.17.1. Training and GGUF conversion have **not been executed here**; the notebook checks compatibility rather than claiming a measured Kaggle success or guaranteed quality gain.

## 1. Generate the dataset locally

From this checkout, with the installed Stockfish path (adjust if necessary):

```sh
bun finetune/generate.ts --out /tmp/luna-dataset-smoke --limit 9 --depth 6 --stockfish /opt/homebrew/bin/stockfish
```

This analyzes nine source positions **plus three reserved benchmarks**, sequentially with one Stockfish process, one thread and 32 MB hash. It writes only into the explicit output directory. A tiny smoke dataset can have empty validation/test splits and is unsuitable for training. To make the first useful dataset:

```sh
bun finetune/generate.ts --out /path/to/luna-talk-aloud --limit 350 --depth 18 --multipv 3 --seed luna-v1 --stockfish /opt/homebrew/bin/stockfish
```

`--limit` counts source positions, not examples. Three levels, up to two distinct narrative targets per level and one wrapper target yield **up to 2,450 examples** by default, often fewer after rejection/deduplication. `--variants 3 --limit 1500` is a larger run (up to 15,000 examples); start small and inspect the manifest first. Engine time depends on position complexity and includes after-move analysis and the app's depth-14 threat probes. Nothing trains or calls a model by default.

`--movetime-ms 1000` caps **each** engine search instead of using fixed depth, including probes. Depth remains the requested setting; packet metadata records the actual completed depth. Wall-time mode is faster to budget but is not bitwise deterministic. Fixed-depth searches use clean hashes. The app's real `evidenceFor`, move replay, claim verification and template builder produce every packet and target.

Sources are CC0 opening mainlines in `vendor/chess-openings`, existing narration fixture **positions** (analyzed afresh, no synthetic evaluations copied), and optionally imported games. Source positions are deduplicated, seeded and selected deterministically. Normal examples cover the played opening/game move (`why_mistake`, which also classifies good moves from evidence) or the engine best move. Inspect the dataset's mix: opening-only data contains many reasonable moves, so add middle/endgame game positions for more refutations.

For imported games, make a consistent SQLite backup/export **outside the live app DB**, then opt in:

```sh
bun finetune/generate.ts --out /path/to/luna-with-games --games-db /path/to/app-backup.db --limit 350 --stockfish /opt/homebrew/bin/stockfish
```

The importer opens that file read-only, reads stored `games.game_json` plies, and drops player identities/headers/comments. Board positions can still identify a game; keep the Kaggle Dataset private and use only games you have permission to use. No database is auto-discovered, opened for writing or migrated.

An interrupted run resumes with **the identical command and checkout**. Each completed position has an atomic checkpoint. Changing options, source contents or git SHA requires a new output directory; this prevents mixing experiments. Resume starts/stops its own engine but reuses completed evidence. Use one writer per directory. Teacher nondeterminism and time-limited search are frozen by checkpoints, not promised reproducible across fresh runs.

### Wording diversity with board verification

Every target is tested against the same `checkDraft` acceptance gate that production calls, plus the same move-reference link check. It checks whole parsed board statements against the current/replayed board, the required supplied move sequence, move references and level word limits. Supplied engine evaluations/intent restrictions stay exact; unknown grammatical forms still fail closed.

`claimPhrasings` proposes canonical, beginner-definition and two conversational variants for every selected claim type. Only admitted variants survive. The current verifier admits alternate board statements with named pieces/squares, counts, attacks/defences, checks, hanging/pins, captures and explicitly scoped PV positions. It also retains fixed evidence and neutral sentences; unsupported paraphrases are rejected. The manifest reports candidate/rejection counts. This is deliberately modest diversity, not a claim that every fact can be reworded. The main target is the short template script, **never the entire allowed-sentence inventory** that caused Gemma's 246-word Rd2 answer. The recipe imports the app’s verifier, rather than implementing a more permissive training-only checker.

### Optional rejection-sampling teacher

Use this only when you explicitly want model calls and have reserved the heavy slot. It adds accepted teacher targets **only to the training split**, with one attempt per level by default. Validation/test and benchmarks stay template-derived.

For the user's existing Ollama, with the model already installed:

```sh
bun finetune/generate.ts --out /path/to/luna-distilled --limit 350 --depth 18 --stockfish /opt/homebrew/bin/stockfish --teacher-url http://127.0.0.1:11434 --teacher-model gemma4:e2b --teacher-ollama --teacher-attempts 1
```

Ollama native `/api/chat` gets `think:false`, `num_predict:640`, temperature 0.3. Other OpenAI-compatible origins use `/v1/chat/completions`, `max_tokens:640`, `reasoning_effort:"none"`; servers must honour it. Responses containing a reasoning field are discarded. Set `TEACHER_API_KEY` only if the chosen server needs it; it is never saved. A non-local URL sends the evidence there, so choose it deliberately. The generator never downloads, starts, unloads or stops a teacher/daemon. It records attempts, accepted counts and transport failures; rejected drafts are not training examples. The same exact verifier can legitimately reject every teacher response.

## 2. Upload a private Kaggle Dataset

In Kaggle, create a **private** Dataset named e.g. `luna-talk-aloud`. Upload these files from the output directory:

- `train.jsonl`, `val.jsonl`, `test.jsonl`, `benchmarks.jsonl`
- `manifest.json`, `template-parity.json`

Keep `checkpoints/` and `plan.json` locally for resuming; the notebook does not need them. Each JSONL row has a standard `messages` chat array plus `id`, split/source/kind metadata, request and evidence packet. The final assistant message is the target. Few-shot assistant messages remain context and receive no training loss.

Splits use an 80/10/10 seeded hash of board/side/castling/en-passant; clocks are ignored. All wording variants and levels of the same position remain together. Rd2, pin and fork are always excluded from train/val and written separately to `benchmarks.jsonl`. Adjacent positions from a game/opening can still be similar across splits; this is FEN holdout, not game-family holdout. For a stronger final evaluation, reserve entire games separately.

## 3. Configure and run Kaggle

1. Create a Notebook → Import Notebook → upload `finetune/kaggle_lfm2_lora.ipynb`.
2. Settings: **GPU T4 or P100**, **Internet on**, persistence/output saving on. Use one GPU; dual T4 is not required. Have sufficient remaining GPU quota. The notebook refuses to run outside Kaggle.
3. Add Input → attach the private dataset above. Edit `DATA_DIR` to its actual `/kaggle/input/...` mount (nested version paths can vary).
4. Keep `MODEL_ID = "LiquidAI/LFM2-350M"` initially. Change only that line to `"LiquidAI/LFM2-1.2B"` for the larger LFM. This recipe does not claim that Gemma's different architecture/template fits the same settings; Gemma E2B is optional as a **teacher**.
5. Run all cells. They install the pinned packages **inside Kaggle**, download the original HF model there, verify its tokenizer output against the dataset's runtime-format oracle, and train a rank-16 LoRA over all linear layers (including hybrid block projections).
6. Inspect validation loss in `eval-metrics.json`. Defaults: batch 1, accumulate 16, learning rate 1e-4, cosine schedule, 5% warmup, 0.05 LoRA dropout, gradient checkpointing, FP16, at most two epochs/400 steps and three training hours. This is a small first experiment, not tuned hyperparameters. Non-empty splits are required. Rows over 8,192 tokens are dropped and counted; targets are never silently truncated.
7. Test generation uses the first 100 held-out rows plus all three benchmarks, the production first-attempt token budgets (640 narrative, 80 wrapper), and writes raw `generations.jsonl`. These are **not verifier-approved** until scored locally. `test-selection.json` records the selected limit.
8. Export merges the adapter on CPU, preserves the original chat template, builds only llama.cpp's CPU quantizer, creates F16 GGUF temporarily, then produces **Q4_K_M GGUF**. Adapter, GGUF, license files, data manifest, resolved model/llama.cpp SHAs and generation logs are saved under `/kaggle/working/luna-output`.
9. Save Version with output files, then download that directory. No automatic Hub push or publishing occurs.

No BF16, FlashAttention 2 or 4-bit GPU training is required on these older GPUs. Gradient checkpointing and batch 1 are intended for their 16 GB VRAM; this has not been measured on Kaggle. If OOM occurs, start with 350M, reduce `MAX_LENGTH` (increases explicit drops), or stop and inspect lengths before rerunning. Do not truncate evidence and pretend it matches runtime. Package/API/template assertions must pass before spending training time.

Training and conversion are separated: conversion dependencies get their own environment. `LLAMA_REF` pins the [llama.cpp v1.1.1 release commit](https://github.com/ggml-org/llama.cpp/releases/tag/v1.1.1); `run.json` records it. `LLAMA_REF` accepts a branch, tag or commit SHA. HF `MODEL_REVISION` can be pinned to its saved SHA. If you change that pin, conversion requirements may change; export failures must be fixed in Kaggle, not by installing packages locally. Intermediate base/merged weights, caches, compiler files and F16 GGUF live in `/tmp`; output includes only adapter, quantized model and small logs, with an explicit 19 GB safety check below the requested 20 GB budget. The training time cap does not cover installation, generation or conversion; leave several hours of session allowance. There is no guarantee of finishing before Kaggle's current account/session quota.

## 4. Score the downloaded generations without a model

Use the original local dataset directory and the downloaded file. Match the notebook's `MAX_TEST_ROWS` (default 100):

```sh
bun finetune/evaluate.ts --data /path/to/luna-talk-aloud --generations /path/to/luna-output/generations.jsonl --limit 100 --out /tmp/luna-notebook-score
```

This starts **no engine or model**. It joins by ID, re-verifies packets/targets/prompt parity, rejects cross-split FEN leakage, duplicate or unknown IDs, counts missing/failed responses as rejected, and writes `report.json`. Read acceptance by narrative/wrapper, latency percentiles and exact rejection sentences. Notebook GPU latency is not directly comparable with Mac CPU latency. Validation loss alone does not establish success.

## 5. Evaluate the GGUF through the real runtime

Reserve a heavy slot, then run sequentially (no Stockfish needed because packets are stored):

```sh
bun finetune/evaluate.ts --data /path/to/luna-talk-aloud --model /path/to/luna-output/luna-talk-aloud-Q4_K_M.gguf --llama-server /opt/homebrew/bin/llama-server --threads 1 --gpu-layers 0 --limit 100 --out /tmp/luna-gguf-score
```

The evaluator starts its **own** offline llama-server on a free loopback port, checks `/apply-template` matches the LFM2 format, runs the actual narrator retries/wrapper/fallback pipeline, and closes that server in `finally` (also on Ctrl-C). It never touches the app or Ollama. `attempts.jsonl` contains raw drafts and rejection reasons; `report.json` reports narrative/wrapper acceptance, case modes and latency. Template fallback is **never counted as model success**. Compare first attempts as well as final mode, and use the same evidence directory/settings for baseline and trained GGUF. `--limit 0` runs just Rd2/pin/fork.

Historical observations included for context: LFM 350M 0/3 fixture cases, LFM2 1.2B 0/3, Gemma E2B thinking-off 2/3. Rd2 specifically rejected all three narrative and all three wrapper attempts in each comparison: LFM models invented facts/continuations; Gemma's facts passed but its narrative was 246 words versus 115 allowed, and its harmless wrapper paraphrases were outside the exact whitelist. Approximate Rd2 pipeline times were 23.3 s / 79 s / 44 s. These are tiny historical samples, **not fresh controlled benchmark results**; the installed 350M baseline was LFM2.5-350M, whereas this training recipe starts with the requested LFM2-350M. Re-evaluate any base model you want a controlled before/after comparison against.

## 6. Import after evaluation

Open Luna → Settings → **Narrator models** → **Import a local GGUF**. Enter the downloaded Q4_K_M file’s absolute path, choose Reference (keep the existing file) or Copy, then click **Import local model**. Activate it from the installed list as the explanation model. Keep the base model available for comparison. The manager validates the GGUF and installed llama.cpp support; no custom runtime template override is needed because the exported tokenizer template is embedded. Use Model narration, explain a held-out mistake, and hover the highlighted moves. Keep template fallback and the verifier enabled.

## Licenses and provenance

- **LFM2 weights/adapter/merged GGUF:** [LFM Open License v1.0](https://huggingface.co/LiquidAI/LFM2-350M/blob/main/LICENSE), not Apache/MIT. It permits modification and redistribution subject to conditions. Commercial use is conditioned on the legal entity not exceeding the USD 10 million annual-revenue threshold; commercial use above it requires a separate license. Qualified nonprofits have the stated exception for noncommercial/research use. Redistribution must include the license, mark modifications, and retain applicable copyright/patent/trademark/attribution and NOTICE information. Read the full terms for your use. The notebook saves license/NOTICE files and a modification notice with the adapter/GGUF. Do not relabel model derivatives CC0.
- **Openings:** CC0 1.0 public-domain dedication. Pinned origin/hash and the full legal text are in [vendor/chess-openings/SOURCE.md](../vendor/chess-openings/SOURCE.md) and `COPYING.txt`. Only its data was included; no Lichess code/CSS/assets were copied.
- **Stockfish:** run the separately installed engine via UCI. The dataset stores analysis output and Luna-authored factual text, not engine source/weights/binaries. Running a GPL program does not automatically license its output under GPL ([GNU FAQ on output](https://www.gnu.org/licenses/gpl-faq.html#GPLOutput)); independently applicable rights still matter. [Stockfish's GPL obligations](https://stockfishchess.org/about/#about-the-gpl) apply if distributing its binaries/modified source; this recipe distributes neither and copies no Stockfish GPL code.
- **Imported games/teacher:** use only authorized game data and comply with the teacher's model/license terms. Acceptance by the chess verifier checks factual form, not redistribution rights. A teacher URL is opt-in and does not give this script permission to download models.

The generator/scorer/notebook have focused tests for determinism, target acceptance, runtime message/template parity, temporary writes, leakage grouping and rejection scoring. Kaggle GPU execution, adapter quality and export/import of a **trained** GGUF remain validation steps for the user's Kaggle run.
