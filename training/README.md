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

Credentials: `KAGGLE_API_TOKEN` in `luna/.env`. The runner reads only that key and passes it to the Kaggle CLI's environment; it is never printed. The CLI runs through `uvx` (pinned `kaggle==2.2.5` on Python 3.12), so nothing is installed into the project.

Flags: `--dataset <dir>` (default `dataset`), `--accelerator <name>`, `--timeout <seconds>`, `--dry-run`. `KAGGLE_USERNAME` overrides the account name the CLI reports.

The kernel finds the dataset by its `luna.insights.v1` manifest and the base model by its mounted `gemma-4-e4b-it` folder, falling back to Hugging Face `google/gemma-4-E4B-it` if the Kaggle Model is not mounted. The run is capped at 3 hours of training plus generation and GGUF export, inside Kaggle's 12-hour session limit. GPU runs need a phone-verified Kaggle account and use the weekly GPU quota.

`training/.staging/` and `training/runs/` are gitignored.
