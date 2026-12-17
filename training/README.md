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
