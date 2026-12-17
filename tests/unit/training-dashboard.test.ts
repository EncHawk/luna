import { expect, test } from "bun:test";
import { parseKernelLog, parseQuota } from "../../training/kaggle";

const event = (data: string, time = 1) => ({ stream_name: "stdout", time, data });

test("dashboard parser reads progress lines, the last tqdm frame and the traceback", () => {
  const log = JSON.stringify([
    event("dataset: /kaggle/input/x | model: /kaggle/input/m\n", 50),
    event('LUNA_PROGRESS {"phase": "train", "elapsed": 200, "step": 0, "max_steps": 180, "epoch": 0.0, "epochs": 2.0}\n', 200),
    event("\r  1%|          | 1/180 [00:10<30:00]\r  3%|▎         | 5/180 [00:50<29:00]\n", 250),
    event('LUNA_PROGRESS {"phase": "train", "elapsed": 260, "step": 5, "max_steps": 180, "epoch": 0.06, "epochs": 2.0, "loss": 2.41, "learning_rate": 5e-05}\n', 260),
    event('LUNA_PROGRESS {"phase": "train", "elapsed": 400, "step": 50, "max_steps": 180, "epoch": 0.56, "epochs": 2.0, "eval_loss": 1.9}\n', 400),
    event("Traceback (most recent call last):\n  File \"/kaggle/src/script.py\", line 199\nAssertionError\n", 410),
  ]);
  const parsed = parseKernelLog(log);
  expect(parsed.runSeconds).toBe(410);
  expect(parsed.progress).toHaveLength(3);
  expect(parsed.progress[1]).toMatchObject({ step: 5, loss: 2.41, epoch: 0.06 });
  expect(parsed.progress[2]?.eval_loss).toBe(1.9);
  expect(parsed.tail).toContain("  3%|▎         | 5/180 [00:50<29:00]");
  expect(parsed.tail.some(l => l.startsWith("LUNA_PROGRESS"))).toBe(false);
  expect(parsed.error).toContain("AssertionError");
});

test("dashboard parser falls back to Trainer's own log dicts", () => {
  const log = JSON.stringify([event("{'loss': '2.5', 'grad_norm': 0.8, 'learning_rate': 0.0001, 'epoch': 0.1}\n{'eval_loss': 2.1, 'epoch': 0.3}\n")]);
  const parsed = parseKernelLog(log);
  expect(parsed.progress).toEqual([
    { phase: "train", loss: 2.5, grad_norm: 0.8, learning_rate: 0.0001, epoch: 0.1 },
    { phase: "train", eval_loss: 2.1, epoch: 0.3 },
  ]);
  expect(parsed.error).toBeNull();
  expect(parseKernelLog("not json").progress).toEqual([]);
});

test("dashboard parser reads the plain-text stream from `kernels logs -f`", () => {
  const text = 'dataset: x\nLUNA_PROGRESS {"phase": "train", "elapsed": 9, "step": 10, "max_steps": 180, "epoch": 0.11, "epochs": 2, "loss": 2.2}\n'
    + "  0%|          | 0/180 [00:28<?, ?it/s]Traceback (most recent call last):\n  File \"x\"\nNotImplementedError: bf16\n";
  const parsed = parseKernelLog(text);
  expect(parsed.progress).toEqual([{ phase: "train", elapsed: 9, step: 10, max_steps: 180, epoch: 0.11, epochs: 2, loss: 2.2 }]);
  expect(parsed.error).toContain("NotImplementedError: bf16");
});

test("dashboard parser collects minute checkpoints and keeps them out of the log tail", () => {
  const log = JSON.stringify([
    event('LUNA_PROGRESS {"phase": "train", "elapsed": 300, "step": 5, "max_steps": 180, "epoch": 0.06, "epochs": 2.0, "loss": 2.4}\n', 300),
    event('LUNA_CHECKPOINT {"step": 6, "epoch": 0.07, "loss": 2.4, "elapsed": 320, "path": "checkpoints/checkpoint-6", "count": 1, "max_steps": 180}\n', 320),
    event('LUNA_CHECKPOINT {"step": 8, "epoch": 0.09, "loss": 2.3, "elapsed": 381, "path": "checkpoints/checkpoint-8", "count": 2, "max_steps": 180}\n', 381),
  ]);
  const parsed = parseKernelLog(log);
  expect(parsed.checkpoints.map(c => c.step)).toEqual([6, 8]);
  expect(parsed.progress).toHaveLength(1);
  expect(parsed.tail.some(l => l.includes("LUNA_CHECKPOINT"))).toBe(false);
});

test("quota parser reads the kaggle quota table", () => {
  const text = `resource  used   remaining  total   refreshAt
--------  -----  ---------  ------  -------------------------
GPU       0.57h  29.43h     30.00h  2026-12-19T00:00:00+00:00
TPU       0.00h  20.00h     20.00h  2026-12-19T00:00:00+00:00`;
  const q = parseQuota(text);
  expect(q.GPU).toEqual({ used: 0.57, remaining: 29.43, total: 30, refreshAt: "2026-12-19T00:00:00+00:00" });
  expect(q.TPU?.remaining).toBe(20);
});
