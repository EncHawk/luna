# Training on Kaggle

`kaggle.ts` trains the Insights model (Gemma 4 E4B QLoRA, `finetune/kaggle_gemma4_insights.py`) on a Kaggle **GPU T4** through the Kaggle API. Nothing trains on this machine.

```sh
bun training/kaggle.ts run --dry-run   # stage files and print the metadata only
bun training/kaggle.ts run             # upload -> push on T4 -> wait -> download -> score
```

| Step | Command | What it does |
|---|---|---|
| upload | `bun training/kaggle.ts upload` | Copies `train/val/test.jsonl`, `manifest.json` and `template-parity.json` from `dataset/` into a **private** Kaggle Dataset `<user>/luna-insights` (a new version if it exists) and waits until it is ready. |
| push | `bun training/kaggle.ts push` | Pushes the training script as the private kernel `<user>/luna-insights-e4b` with `--accelerator NvidiaTeslaT4`, internet on, the dataset and the Kaggle Model `google/gemma-4/transformers/gemma-4-e4b-it/1` (Apache 2.0) attached. |
| status / wait | `bun training/kaggle.ts wait` | Polls every minute until the run completes, errors or is cancelled. |
| output | `bun training/kaggle.ts output` | Downloads `/kaggle/working` into `training/runs/<stamp>/` (adapter, Q4_K_M GGUF of ~5 GB, `generations.jsonl`, `run.json`, log) and scores the generations with `finetune/insights/evaluate.ts` into `score.json`. |
| export | `bun training/kaggle.ts export --adapter training/runs/<run>/luna-output` | CPU only, no GPU hours. Uploads a trained adapter as the private dataset `<user>/luna-insights-adapter`, runs the same script as `<user>/luna-insights-e4b-export`, which finds the adapter, skips training and generation, merges it and builds the Q4_K_M GGUF, then downloads and scores like `output`. Use it when a run trained but failed during export. |

## Live dashboard

```sh
bun training/kaggle.ts dashboard        # http://127.0.0.1:8787  (--port to change)
```

`training/dashboard.html` shows epoch and step progress (with an ETA), the latest train and eval loss, a loss-by-step chart, the phase (training, generating test prompts, exporting GGUF), any traceback, and the last 40 log lines. It refreshes every 10 seconds. While the kernel runs, the server keeps a `kaggle kernels logs -f` stream open (plain `kernels logs` is empty until a run ends) and reads the `LUNA_PROGRESS {...}` lines the training script prints every 5 steps. Older runs without those lines fall back to the Trainer's own `{'loss': ...}` lines. Open it through the server, not as a file: the browser cannot call the Kaggle API itself.

Credentials: `KAGGLE_API_TOKEN` in `luna/.env`. The runner reads only that key and passes it to the Kaggle CLI's environment; it is never printed. The CLI runs through `uvx` (pinned `kaggle==2.2.5` on Python 3.12), so nothing is installed into the project.

Flags: `--dataset <dir>` (default `dataset`), `--accelerator <name>`, `--timeout <seconds>`, `--dry-run`. `KAGGLE_USERNAME` overrides the account name the CLI reports.

The kernel finds the dataset by its `luna.insights.v1` manifest and the base model by its mounted `gemma-4-e4b-it` folder, falling back to Hugging Face `google/gemma-4-E4B-it` if the Kaggle Model is not mounted. The run is capped at 3 hours of training plus generation and GGUF export, inside Kaggle's 12-hour session limit. GPU runs need a phone-verified Kaggle account and use the weekly GPU quota.

`training/.staging/` and `training/runs/` are gitignored.

## Checkpoints and GPU quota

While training, the kernel saves a checkpoint (LoRA adapter, optimizer, scaler and RNG state) about **every minute** into `/kaggle/working/luna-output/checkpoints/`, keeping the newest two. Each save prints a `LUNA_CHECKPOINT` line, which the dashboard shows as "Last checkpoint", and is appended to `luna-output/checkpoints.json`. A session that dies or runs out of time loses at most about a minute of training. On start, the script resumes from the newest `checkpoint-*` it finds in `/kaggle/working` or under `/kaggle/input`, so attaching an earlier run's output to the kernel continues that run.

`bun training/kaggle.ts quota` prints the weekly Kaggle GPU hours used and left, and when they refresh. The dashboard shows the same, refreshed every 5 minutes.

## Did the training work? Run the benchmark

`bun run eval:luna -- --model <ollama model>` is the yardstick for every new Luna. It runs locally through Ollama on the held-out `dataset/test.jsonl` with no engines and no network, scores answers with deterministic rules only (no LLM judge), and writes `dataset/bench/<model>-<time>.json` plus a per-case `.results.jsonl`.

| Suite | Weight | What it measures | A case passes when |
|---|---|---|---|
| insight | 40 | The trained task: the exact training prompt for 45 test positions, 15 per phase | the dataset checker accepts the insight |
| lines | 20 | Reading paired engine lines (`W B, W B` or `..B, W B`): list one side's moves, whose move a SAN is, what comes next | the answer is exactly right |
| followup | 20 | A question after its own insight that the brief answers: the best reply, which of two moves is better, what is threatened | it gives the move, passes the checker and does not repeat the insight |
| tools | 20 | "What happens if I play <alternative>?": the continuation is not in the brief, so it must call `analyse` | it asks about that move, gives the engine's reply, passes the checker and does not repeat itself |

The `analyse` tool is frozen: it answers from the depth-18 lines already in each test row, so runs are reproducible. Generation is greedy (`temperature 0`, `seed 0`).

To judge a new model, import its GGUF into Ollama under a new name, then compare it with the current model's report:

```sh
ollama create luna-v2 -f models/luna-v2.Modelfile
bun run eval:luna -- --model luna-v2 --baseline dataset/bench/luna-<time>.json
```

The comparison is case by case and only runs between reports from the same case set (same test split, `BENCH_VERSION` and `--quick` setting). The verdict is **improved** when the overall score rises by 2 points or more and no suite falls by more than 3. It is **regressed** when any suite falls by more than 3, or the overall score falls by 2 or more. Anything in between is **no clear change**, which is within the noise at these sizes. `--quick` runs about a third of the cases for a fast smoke test, and `--suites insight,lines` runs only some suites. Prompts come from the versioned files in [`prompts/`](../prompts/README.md), and each report records the pinned versions. Bump `BENCH_VERSION` in `finetune/insights/bench/cases.ts` whenever a pinned prompt or a question changes, because that changes what is being measured. Since `luna-bench.v2`, the followup and tools suites run in the same chat prompt (`prompts/coach-chat`) and with the same `analyse` tool result format as the app.

## Leela bridge (arXiv:2610.03695 replication)

`--recipe bridge` trains a different model: the paper "Language Models that Play Chess and Explain Their Moves" (Bhaskar, Cheng & Chen, arXiv:2610.03695v1), phase one ("Pawn", domain adaptation). Leela Chess Zero BT5 (frozen) encodes the position into 16 hidden states of the 64 squares. SmolLM3-3B (frozen) reads them through 16 gated cross-attention blocks, one before every other decoder layer. Only those blocks and 77 new square and piece tokens (`<e4>`, `<wN>`, `<empty>`) train. The board is never written in the text. The decoder has to read it from Leela.

```sh
bun finetune/bridge/generate.ts                       # dataset/bridge: 4 stages, ~260K questions from the puzzle CSV
bun training/kaggle.ts run --recipe bridge            # upload -> push on T4 x2 -> wait -> download -> score
bun finetune/bridge/score.ts training/runs/<run>/bridge-output/generations-*.jsonl
```

The curriculum follows the paper's table 7 and table 8. It covers static and dynamic questions, about the current position and about the position after 1 to 8 given moves (written with Lichess move numbers, after a `turn:` line). Each later stage replays a little of the earlier ones. Every answer is computed by `finetune/bridge/qa.ts` and scored exactly, with no judge.

The kernel downloads SmolLM3-3B and the HF-format Leela weights from the authors' release `princeton-nlp/queen_pawn-8`. It uses only `lc0/`, not their trained bridge. It scales the paper down to two T4s:
- fp16 in place of bf16;
- 8-bit AdamW;
- an effective batch of 64 instead of 256;
- a 10-hour budget, split across the stages in the paper's 50:60:30:100 step ratio, with early stopping on validation loss.

It writes `bridge.safetensors` and per-stage `generations-stage*.jsonl`. Phase two of the paper (teacher seeding, then iterative search distillation) is not built yet.
