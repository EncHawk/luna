# %% [markdown]
# Luna: LoRA SFT for the unchanged talk-aloud verifier
# Run ONLY on Kaggle GPU (T4 or P100), Internet enabled. No local training.
# TRL + PEFT; no Unsloth/FlashAttention/bitsandbytes requirement.
# Upload the generated dataset as a private Kaggle Dataset and attach it.

# %%
# All installs and model downloads are restricted to this Kaggle process.
import os
from pathlib import Path
import subprocess
import sys

if not Path("/kaggle/working").is_dir() or not os.environ.get("KAGGLE_KERNEL_RUN_TYPE"):
    raise RuntimeError("Kaggle only: do not execute this script on your Mac")
subprocess.run([sys.executable, "-m", "pip", "install", "-q",
                "transformers==4.57.3", "trl==0.24.0", "peft==0.17.1",
                "datasets==4.3.0", "accelerate==1.11.0", "sentencepiece==0.2.1"], check=True)

# %%
import gc
import json
import shutil
import time
import hashlib
import importlib.metadata
import torch
from datasets import Dataset
from transformers import AutoModelForCausalLM, AutoTokenizer, TrainerCallback, set_seed
from peft import LoraConfig, get_peft_model
from trl import SFTConfig, SFTTrainer

MODEL_ID = "LiquidAI/LFM2-350M"  # One-line switch: "LiquidAI/LFM2-1.2B"
MODEL_REVISION = "main"  # Resolved commit SHA is saved in run.json; pin it on repeat runs.
DATA_DIR = Path("/kaggle/input/luna-talk-aloud")  # Edit to the attached Dataset's path.
OUT = Path("/kaggle/working/luna-output")
CACHE = Path("/tmp/luna-hf-cache")
LLAMA_REF = "1579b02545274244eb159d204218d8dfab37baf0"  # llama.cpp v1.1.1
SEED = 20261211
MAX_LENGTH = 4096  # App runtime default, no silent truncation.
EPOCHS = 2
MAX_STEPS = 400  # Hard cap (~2 epochs for 2-3k examples at effective batch 16).
MAX_TRAIN_SECONDS = 3 * 60 * 60  # Leave time for test generation + CPU export.
MAX_TEST_ROWS = 100  # Fixed prefix of test rows, plus ALL 3 benchmarks.
EXPORT_GGUF = True

if MODEL_ID not in ("LiquidAI/LFM2-350M", "LiquidAI/LFM2-1.2B"):
    raise ValueError("This checked recipe is for LFM2; Gemma is an optional teacher, not a one-line training switch")
if not torch.cuda.is_available():
    raise RuntimeError("Select GPU T4 or P100 in Kaggle Settings")
set_seed(SEED)
OUT.mkdir(parents=True, exist_ok=True)
manifest = json.loads((DATA_DIR / "manifest.json").read_text())

def read_rows(name):
    return [json.loads(line) for line in (DATA_DIR / name).read_text().splitlines() if line.strip()]

raw = {split: read_rows(split + ".jsonl") for split in ("train", "val", "test")}
benchmarks = read_rows("benchmarks.jsonl")
if any(not raw[s] for s in raw):
    raise RuntimeError("Need non-empty train/val/test splits; generate more positions, not a tiny smoke dataset")
seen = {}
for split, rows in list(raw.items()) + [("test", benchmarks)]:
    for row in rows:
        key = " ".join(row["request"]["fen"].split()[:4])
        if key in seen and seen[key] != split:
            raise RuntimeError("FEN leakage between splits")
        seen[key] = split

tokenizer = AutoTokenizer.from_pretrained(MODEL_ID, revision=MODEL_REVISION, cache_dir=CACHE)
# Keep the official template; save it unchanged into the merged model/GGUF.
# Text-only LFM2 formatting must match our independent runtime oracle exactly.
def format_lfm2(messages, generation_prompt=True):
    return "<|startoftext|>" + "".join(
        "<|im_start|>" + m["role"] + "\n" + m["content"] + "<|im_end|>\n"
        for m in messages
    ) + ("<|im_start|>assistant\n" if generation_prompt else "")

parity = json.loads((DATA_DIR / "template-parity.json").read_text())
assert tokenizer.apply_chat_template(parity["messages"], tokenize=False, add_generation_prompt=True) == parity["generationPrompt"] == format_lfm2(parity["messages"])
assert tokenizer.bos_token == "<|startoftext|>"
stop_id = tokenizer.convert_tokens_to_ids("<|im_end|>")
assert stop_id != tokenizer.unk_token_id
if tokenizer.pad_token_id is None:
    tokenizer.pad_token = tokenizer.eos_token

# Tokenize once, with a final-completion mask. Few-shot assistant examples are input,
# never training labels. No template rewriting or extra BOS/EOS insertion.
dropped = {s: 0 for s in raw}
def tokenize_rows(rows, split):
    encoded = []
    for row in rows:
        messages = row["messages"]
        prompt = tokenizer.apply_chat_template(messages[:-1], tokenize=False, add_generation_prompt=True)
        full = tokenizer.apply_chat_template(messages, tokenize=False, add_generation_prompt=False)
        assert prompt == format_lfm2(messages[:-1])
        assert full == format_lfm2(messages, False)
        assert full.startswith(prompt)
        prefix = tokenizer(prompt, add_special_tokens=False)["input_ids"]
        ids = tokenizer(full, add_special_tokens=False)["input_ids"]
        if len(ids) > MAX_LENGTH:
            dropped[split] += 1
            continue
        assert ids[:len(prefix)] == prefix, "Tokenizer boundary changed; do not silently train the wrong mask"
        encoded.append({"input_ids": ids, "completion_mask": [0] * len(prefix) + [1] * (len(ids) - len(prefix))})
    if not encoded:
        raise RuntimeError("All rows exceeded context; inspect evidence size before spending GPU time")
    return Dataset.from_list(encoded)

train = tokenize_rows(raw["train"], "train")
val = tokenize_rows(raw["val"], "val")
# T4/P100 lack BF16. SDPA uses PyTorch's supported fallback, not FlashAttention 2.
model = AutoModelForCausalLM.from_pretrained(MODEL_ID, revision=MODEL_REVISION,
            cache_dir=CACHE, torch_dtype=torch.float16, attn_implementation="sdpa")
model.config.use_cache = False
resolved_model_sha = getattr(model.config, "_commit_hash", None)
# all-linear includes LFM2 attention, MLP AND convolution-block projections;
# avoids treating this hybrid architecture like Llama (q_proj/v_proj only).
model = get_peft_model(model, LoraConfig(r=16, lora_alpha=32, lora_dropout=0.05,
            target_modules="all-linear", bias="none", task_type="CAUSAL_LM"))
model.print_trainable_parameters()

class TimeBudget(TrainerCallback):
    def on_train_begin(self, args, state, control, **kwargs):
        self.started = time.monotonic()
    def on_step_end(self, args, state, control, **kwargs):
        if time.monotonic() - self.started >= MAX_TRAIN_SECONDS:
            control.should_training_stop = True
        return control

steps_per_epoch = max(1, (len(train) + 15) // 16)
args = SFTConfig(output_dir=str(OUT / "checkpoints"), seed=SEED, data_seed=SEED,
    num_train_epochs=EPOCHS, max_steps=min(MAX_STEPS, steps_per_epoch * EPOCHS),
    per_device_train_batch_size=1, per_device_eval_batch_size=1, gradient_accumulation_steps=16,
    learning_rate=1e-4, lr_scheduler_type="cosine", warmup_ratio=0.05, weight_decay=0.01,
    max_grad_norm=1.0, optim="adamw_torch", fp16=True, bf16=False,
    gradient_checkpointing=True, gradient_checkpointing_kwargs={"use_reentrant": False},
    eval_strategy="steps", eval_steps=max(1, min(50, steps_per_epoch)),
    save_strategy="no", logging_steps=5, report_to="none",
    max_length=MAX_LENGTH, packing=False, completion_only_loss=True,
    dataset_kwargs={"skip_prepare_dataset": True}, dataloader_num_workers=0)
trainer = SFTTrainer(model=model, args=args, train_dataset=train, eval_dataset=val,
                     processing_class=tokenizer, callbacks=[TimeBudget()])
start = time.monotonic()
trainer.train()
metrics = trainer.evaluate()
trainer.save_model(str(OUT / "adapter"))
tokenizer.save_pretrained(OUT / "adapter")
(OUT / "eval-metrics.json").write_text(json.dumps(metrics, indent=2))

# %%
# Generate RAW held-out answers, not templates. Bun evaluator performs acceptance.
# Same first-attempt budgets as production: 360 narrative / 80 wrapper tokens.
model.eval()
model.gradient_checkpointing_disable()
model.config.use_cache = True
test_rows = raw["test"][:MAX_TEST_ROWS] + benchmarks
with (OUT / "generations.jsonl").open("w") as stream:
    for row in test_rows:
        prompt = tokenizer.apply_chat_template(row["messages"][:-1], tokenize=False, add_generation_prompt=True)
        inputs = tokenizer(prompt, return_tensors="pt", add_special_tokens=False).to("cuda")
        budget = 80 if row["kind"] == "wrapper" else 360
        began = time.monotonic()
        record = {"id": row["id"], "text": "", "elapsedMs": 0}
        if inputs.input_ids.shape[-1] + budget > MAX_LENGTH:
            record["error"] = "Prompt plus generation budget exceeds runtime context"
        else:
            with torch.inference_mode():
                output = model.generate(**inputs, max_new_tokens=budget, do_sample=True,
                      temperature=0.3, top_p=0.95, top_k=40, repetition_penalty=1.0,
                      eos_token_id=stop_id, pad_token_id=tokenizer.pad_token_id)
            torch.cuda.synchronize()
            record["text"] = tokenizer.decode(output[0, inputs.input_ids.shape[-1]:], skip_special_tokens=True).strip()
        record["elapsedMs"] = (time.monotonic() - began) * 1000
        stream.write(json.dumps(record) + "\n")
        stream.flush()
# Copy the exact scored subset so the local scorer expects every generation ID.
(OUT / "test-selection.json").write_text(json.dumps({"limit": MAX_TEST_ROWS, "rows": len(test_rows)}, indent=2))

# %%
# Merge once on CPU to avoid a second full GPU copy, then export via llama.cpp.
model = model.to("cpu")
merged = model.merge_and_unload()
merged_dir = Path("/tmp/luna-merged")
merged.save_pretrained(merged_dir, safe_serialization=True, max_shard_size="2GB")
tokenizer.save_pretrained(merged_dir)
# The tokenizer's original template is the one llama-server will apply.
assert (merged_dir / "chat_template.jinja").exists() or "chat_template" in json.loads((merged_dir / "tokenizer_config.json").read_text())
del trainer, model, merged
gc.collect()
torch.cuda.empty_cache()
from huggingface_hub import hf_hub_download, list_repo_files
license_dir = OUT / "license"
license_dir.mkdir(exist_ok=True)
for filename in list_repo_files(MODEL_ID, revision=resolved_model_sha or MODEL_REVISION):
    if filename.upper() in ("LICENSE", "LICENSE.TXT", "NOTICE", "NOTICE.TXT"):
        src = hf_hub_download(MODEL_ID, filename, revision=resolved_model_sha or MODEL_REVISION, cache_dir=CACHE)
        shutil.copy(src, license_dir / Path(filename).name)
(license_dir / "MODIFICATIONS.txt").write_text(
    "Luna LoRA SFT modified the base model weights. Merged and quantized Q4_K_M.\n"
    + "Base: " + MODEL_ID + " at " + str(resolved_model_sha) + "\n"
    + "Training provenance: manifest.json and run.json. Retain the base license/notices.\n")
shutil.copy(DATA_DIR / "manifest.json", OUT / "manifest.json")
llama_sha = None
if EXPORT_GGUF:
    llama_dir = Path("/tmp/luna-llama.cpp")
    subprocess.run(["git", "clone", "--depth", "1", "--no-checkout",
                    "https://github.com/ggml-org/llama.cpp", str(llama_dir)], check=True)
    subprocess.run(["git", "-C", str(llama_dir), "fetch", "--depth", "1", "origin", LLAMA_REF], check=True)
    llama_sha = subprocess.check_output(["git", "-C", str(llama_dir), "rev-parse", "FETCH_HEAD"], text=True).strip()
    subprocess.run(["git", "-C", str(llama_dir), "checkout", "--detach", llama_sha], check=True)
    # Conversion deps go into a separate environment, so they cannot break training pins.
    export_env = Path("/tmp/luna-export-venv")
    subprocess.run([sys.executable, "-m", "venv", "--system-site-packages", str(export_env)], check=True)
    export_python = str(export_env / "bin/python")
    subprocess.run([export_python, "-m", "pip", "install", "-q", "-r",
                    str(llama_dir / "requirements/requirements-convert_hf_to_gguf.txt")], check=True)
    subprocess.run(["cmake", "-S", str(llama_dir), "-B", str(llama_dir / "build"),
                    "-DGGML_CUDA=OFF", "-DGGML_NATIVE=OFF", "-DLLAMA_CURL=OFF",
                    "-DLLAMA_BUILD_TESTS=OFF"], check=True)
    subprocess.run(["cmake", "--build", str(llama_dir / "build"), "--target", "llama-quantize", "-j", "2"], check=True)
    f16 = Path("/tmp/luna-f16.gguf")
    subprocess.run([export_python, str(llama_dir / "convert_hf_to_gguf.py"), str(merged_dir),
                    "--outfile", str(f16), "--outtype", "f16"], check=True)
    gguf = OUT / "luna-talk-aloud-Q4_K_M.gguf"
    subprocess.run([str(llama_dir / "build/bin/llama-quantize"), str(f16), str(gguf), "Q4_K_M"], check=True)
    gguf_sha = hashlib.file_digest(gguf.open("rb"), "sha256").hexdigest()
    f16.unlink()
    # Adapter + GGUF are durable outputs; intermediate HF weights and caches remain /tmp.
    shutil.rmtree(merged_dir)
    shutil.rmtree(llama_dir)
run = {"model": MODEL_ID, "modelRevision": resolved_model_sha, "llamaCppRevision": llama_sha,
       "ggufSha256": gguf_sha if EXPORT_GGUF else None,
       "seed": SEED, "maxLength": MAX_LENGTH, "maxSteps": args.max_steps,
       "trainRows": len(train), "valRows": len(val), "droppedForLength": dropped,
       "testRows": len(test_rows), "trainingAndEvalSeconds": time.monotonic() - start,
       "gpu": torch.cuda.get_device_name(), "datasetFingerprint": manifest["fingerprint"],
       "versions": {p: importlib.metadata.version(p) for p in ("torch", "transformers", "trl", "peft", "datasets", "accelerate")}}
(OUT / "run.json").write_text(json.dumps(run, indent=2))
size = sum(p.stat().st_size for p in OUT.rglob("*") if p.is_file())
if size > 19 * 1000**3:
    raise RuntimeError("Outputs exceed safety margin below Kaggle's 20 GB budget")
print(json.dumps(run, indent=2))
print("Download luna-output/: adapter/, Q4_K_M GGUF, license/, generations.jsonl, run.json.")
