# %% [markdown]
# Luna: Gemma 4 E4B QLoRA SFT for Insights prose (Maia + Stockfish features -> coach text)
# Dataset: bun finetune/insights/generate.ts (Sonnet 5.5 teacher, hardcoded checker).
# Run ONLY on Kaggle GPU (T4 or P100), Internet enabled. No local training.
# TRL + PEFT + bitsandbytes NF4; text-only, thinking disabled.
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
                "transformers==5.10.1", "trl==1.0.0", "peft==0.19.0", "bitsandbytes>=0.46.1",
                "datasets==4.8.4", "accelerate==1.13.0", "sentencepiece==0.2.1"], check=True)
# Kaggle's image ships torchao 0.10; peft 0.19 raises ImportError on it (instead of skipping it)
# when it wraps plain FP16 Linear layers for the merge. Luna never uses torchao, so remove it.
subprocess.run([sys.executable, "-m", "pip", "uninstall", "-y", "-q", "torchao"], check=False)

# %%
os.environ.setdefault("PYTORCH_CUDA_ALLOC_CONF", "expandable_segments:True")  # Before torch initializes CUDA.
# Kaggle's T4 is "T4 x2": with two visible GPUs the Trainer wraps the model in DataParallel and
# doubles the batch, but the quantized model lives on GPU 0 and compute_loss needs batch 1.
os.environ["CUDA_VISIBLE_DEVICES"] = "0"
import gc
import json
import shutil
import time
RUN_STARTED = time.monotonic()  # Dashboard run clock (after package installs).
import hashlib
import importlib.metadata
import torch
from datasets import Dataset
from transformers import AutoModelForCausalLM, AutoTokenizer, TrainerCallback, BitsAndBytesConfig, set_seed
from peft import LoraConfig, get_peft_model, PeftModel
from trl import SFTConfig, SFTTrainer

MODEL_ID = "google/gemma-4-E4B-it"  # Student for the Insights tab (E2B was too weak for prose).
MODEL_REVISION = "main"  # Resolved commit SHA is saved in run.json; pin it on repeat runs.
DATA_DIR = Path("/kaggle/input/luna-insights")  # Fallback; the attached Dataset is found by its manifest.
KAGGLE_MODEL = "google/gemma-4/transformers/gemma-4-e4b-it/1"  # Attached by training/kaggle.ts (Apache 2.0).
OUT = Path("/kaggle/working/luna-output")
CACHE = Path("/tmp/luna-hf-cache")
LLAMA_REF = "1579b02545274244eb159d204218d8dfab37baf0"  # llama.cpp v1.1.1
SEED = 20261211
MAX_LENGTH = 2048  # Insight prompts are ~1K tokens; rows over this are dropped and counted, never truncated.
EPOCHS = 2
MAX_STEPS = 400  # Hard cap (~2 epochs for 2-3k examples at effective batch 16).
MAX_TRAIN_SECONDS = 3 * 60 * 60  # Leave time for test generation + CPU export.
MAX_TEST_ROWS = 150  # Fixed prefix of test rows; scored locally by finetune/insights/evaluate.ts.
GEN_TOKENS = 320  # 160 words of prose plus headroom.
EXPORT_GGUF = True

if MODEL_ID != "google/gemma-4-E4B-it":
    raise ValueError("This recipe targets Gemma 4 E4B; other architectures need their own template/memory check")
try:
    from kaggle_secrets import UserSecretsClient
    token = UserSecretsClient().get_secret("HF_TOKEN")
    if token:
        os.environ["HF_TOKEN"] = token
except Exception:
    pass  # Public access or an existing HF_TOKEN may already be sufficient.
def find_dataset_dir():
    # Kaggle has changed mount layouts before: locate the Luna manifest instead of trusting one path.
    for manifest_file in sorted(Path("/kaggle/input").rglob("manifest.json"), key=lambda p: len(p.parts)):
        try:
            if json.loads(manifest_file.read_text()).get("schema") == "luna.insights.v1":
                return manifest_file.parent
        except (OSError, ValueError):
            continue
    return DATA_DIR

def find_kaggle_model():
    # The exact "gemma-4-e4b-it" variation only (not the QAT, GGUF or assistant variants).
    configs = [c for c in Path("/kaggle/input").rglob("config.json") if "gemma-4-e4b-it" in c.parts]
    return min(configs, key=lambda p: len(p.parts)).parent if configs else None

DATA_DIR = find_dataset_dir()
LOCAL_MODEL = find_kaggle_model()
MODEL_SOURCE = str(LOCAL_MODEL) if LOCAL_MODEL else MODEL_ID  # Mounted Kaggle Model, else Hugging Face.
print("dataset:", DATA_DIR, "| model:", MODEL_SOURCE)

def find_trained_adapter():
    # Export-only runs (training/kaggle.ts export) attach an earlier run's adapter as a dataset, with its
    # generations beside it (flat) or one level up (a luna-output/ layout). Training runs never have one.
    for config in sorted(Path("/kaggle/input").rglob("adapter_config.json"), key=lambda p: len(p.parts)):
        if any((d / "generations.jsonl").exists() for d in (config.parent, config.parent.parent)):
            return config.parent
    return None

TRAINED_ADAPTER = find_trained_adapter()
if TRAINED_ADAPTER is None and not torch.cuda.is_available():
    raise RuntimeError("Select GPU T4 or P100 in Kaggle Settings")
print("trained adapter:", TRAINED_ADAPTER or "none attached (training run)", flush=True)
set_seed(SEED)
OUT.mkdir(parents=True, exist_ok=True)
manifest = json.loads((DATA_DIR / "manifest.json").read_text())
assert manifest["schema"] == "luna.insights.v1"
assert manifest["promptVersion"] == "insights.v1"

def read_rows(name):
    return [json.loads(line) for line in (DATA_DIR / name).read_text().splitlines() if line.strip()]

raw = {split: read_rows(split + ".jsonl") for split in ("train", "val", "test")}
if any(not raw[s] for s in raw):
    raise RuntimeError("Need non-empty train/val/test splits; generate more positions, not a tiny smoke dataset")
seen = {}
seen_families = {}
for split, rows in raw.items():
    for row in rows:
        family = row["family"]
        if family in seen_families and seen_families[family] != split:
            raise RuntimeError("Family leakage between splits")
        seen_families[family] = split
        key = " ".join(row["fen"].split()[:4])
        if key in seen and seen[key] != split:
            raise RuntimeError("FEN leakage between splits")
        seen[key] = split

tokenizer = AutoTokenizer.from_pretrained(MODEL_SOURCE, revision=MODEL_REVISION, cache_dir=CACHE)
# Keep the official template; save it unchanged into the merged model/GGUF.
# Text-only Gemma 4 no-thinking formatting must match our independent runtime oracle exactly.
def format_gemma4(messages, generation_prompt=True):
    return "<bos>" + "".join(
        "<|turn>" + ("model" if m["role"] == "assistant" else m["role"]) + "\n" + m["content"].strip() + "<turn|>\n"
        for m in messages
    ) + ("<|turn>model\n" if generation_prompt else "")

parity = json.loads((DATA_DIR / "template-parity.json").read_text())
assert tokenizer.apply_chat_template(parity["messages"], tokenize=False, add_generation_prompt=True, enable_thinking=False) == parity["generationPrompt"] == format_gemma4(parity["messages"])
assert tokenizer.bos_token == "<bos>"
stop_id = tokenizer.convert_tokens_to_ids("<turn|>")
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
        prompt = tokenizer.apply_chat_template(messages[:-1], tokenize=False, add_generation_prompt=True, enable_thinking=False)
        full = tokenizer.apply_chat_template(messages, tokenize=False, add_generation_prompt=False, enable_thinking=False)
        assert prompt == format_gemma4(messages[:-1])
        assert full == format_gemma4(messages, False)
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
def progress(phase, **fields):
    # One JSON line per update; training/kaggle.ts dashboard reads these from the live Kaggle log.
    print("LUNA_PROGRESS " + json.dumps({"phase": phase, "elapsed": round(time.monotonic() - RUN_STARTED), **fields}), flush=True)

start = time.monotonic()
test_rows = raw["test"][:MAX_TEST_ROWS]
if TRAINED_ADAPTER is None:
    # Quantize only the frozen base. Text projections get LoRA; embeddings and
    # multimodal towers stay frozen. P100/T4 use FP16 compute and ordinary SDPA.
    quantization = BitsAndBytesConfig(load_in_4bit=True, bnb_4bit_quant_type="nf4",
                bnb_4bit_use_double_quant=True, bnb_4bit_compute_dtype=torch.float16)
    model = AutoModelForCausalLM.from_pretrained(MODEL_SOURCE, revision=MODEL_REVISION,
                cache_dir=CACHE, dtype=torch.float16, attn_implementation="sdpa",
                quantization_config=quantization, device_map={"": 0})
    model.config.use_cache = False
    resolved_model_sha = "kaggle:" + KAGGLE_MODEL if LOCAL_MODEL else getattr(model.config, "_commit_hash", None)
    # prepare_model_for_kbit_training() upcasts every non-quantized tensor to FP32, and E4B's
    # per-layer embedding table alone needs 10.5 GiB that way: out of memory on a 15 GiB T4.
    # Do the same preparation but upcast only small tensors (norm weights); embeddings and the
    # unused vision/audio towers stay frozen in FP16.
    UPCAST_MAX_ELEMENTS = 1_000_000
    for name, param in model.named_parameters():
        param.requires_grad = False
        if param.dtype in (torch.float16, torch.bfloat16) and param.numel() <= UPCAST_MAX_ELEMENTS \
                and param.__class__.__name__ != "Params4bit":
            param.data = param.data.to(torch.float32)
    model.gradient_checkpointing_enable(gradient_checkpointing_kwargs={"use_reentrant": False})
    model.enable_input_require_grads()
    print(f"GPU memory after load: {torch.cuda.memory_allocated() / 2**30:.2f} GiB")
    model = get_peft_model(model, LoraConfig(r=16, lora_alpha=32, lora_dropout=0.05,
                target_modules=["q_proj", "k_proj", "v_proj", "o_proj", "gate_proj", "up_proj", "down_proj"],
                exclude_modules=r"model\.(vision_tower|audio_tower)\..*", bias="none", task_type="CAUSAL_LM"))
    # The FP16 GradScaler can only unscale FP32 grads; Gemma 4's config dtype leaves some LoRA
    # weights in BF16, which T4s cannot unscale. Trainable weights are tiny, so keep them FP32.
    for name, param in model.named_parameters():
        if param.requires_grad and param.dtype != torch.float32:
            param.data = param.data.to(torch.float32)
    model.print_trainable_parameters()
    assert all(not p.requires_grad for n,p in model.named_parameters() if "lora_" not in n)
    assert all(p.dtype == torch.float32 for p in model.parameters() if p.requires_grad)

    class ProgressLog(TrainerCallback):
        def on_train_begin(self, args, state, control, **kwargs):
            progress("train", step=0, max_steps=state.max_steps, epoch=0.0, epochs=state.num_train_epochs)
        def on_log(self, args, state, control, logs=None, **kwargs):
            numbers = {k: v for k, v in (logs or {}).items() if isinstance(v, (int, float)) and k != "epoch"}
            progress("train", step=state.global_step, max_steps=state.max_steps, epoch=state.epoch or 0.0,
                     epochs=state.num_train_epochs, **numbers)

    CHECKPOINT_SECONDS = 60  # Adapter + optimizer state every minute, so a lost session costs at most ~1 minute.
    CHECKPOINT_LOG = OUT / "checkpoints.json"

    class TimedCheckpoint(TrainerCallback):
        # Trainer only saves by step/epoch; ask for a save whenever a minute has passed since the last one.
        def on_train_begin(self, args, state, control, **kwargs):
            self.last = time.monotonic()
            self.saved = json.loads(CHECKPOINT_LOG.read_text()) if CHECKPOINT_LOG.exists() else []
        def on_step_end(self, args, state, control, **kwargs):
            if time.monotonic() - self.last >= CHECKPOINT_SECONDS:
                control.should_save = True
            return control
        def on_save(self, args, state, control, **kwargs):
            self.last = time.monotonic()
            loss = next((h["loss"] for h in reversed(state.log_history) if "loss" in h), None)
            entry = {"step": state.global_step, "epoch": round(state.epoch or 0.0, 4), "loss": loss,
                     "elapsed": round(time.monotonic() - RUN_STARTED),
                     "path": f"checkpoints/checkpoint-{state.global_step}"}
            self.saved.append(entry)
            CHECKPOINT_LOG.write_text(json.dumps(self.saved, indent=2))
            print("LUNA_CHECKPOINT " + json.dumps({**entry, "count": len(self.saved), "max_steps": state.max_steps}), flush=True)

    def find_resume_checkpoint():
        # Resume from the newest checkpoint of an earlier run: either still in /kaggle/working (re-run in
        # the same session) or attached read-only under /kaggle/input (a previous version's output).
        found = []
        for root in (OUT / "checkpoints", Path("/kaggle/input")):
            if root.exists():
                found += [d for d in root.rglob("checkpoint-*") if d.is_dir() and (d / "trainer_state.json").exists()]
        if not found:
            return None
        return str(max(found, key=lambda d: int(d.name.rsplit("-", 1)[-1])))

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
        # Saving is driven by TimedCheckpoint (every CHECKPOINT_SECONDS); the step trigger never fires by itself.
        save_strategy="steps", save_steps=10**9, save_total_limit=2, save_only_model=False,
        logging_steps=5, report_to="none",
        max_length=MAX_LENGTH, packing=False, completion_only_loss=True,
        dataset_kwargs={"skip_prepare_dataset": True}, dataloader_num_workers=0)
    class CompletionTrainer(SFTTrainer):
        def create_optimizer(self, *args, **kwargs):
            # Trainer/TRL setup can re-cast adapters to the config dtype (BF16) after get_peft_model().
            # The FP16 GradScaler cannot unscale BF16 grads on a T4, so force FP32 just before the
            # optimizer captures the parameters, and log what was found.
            found = {}
            for param in self.model.parameters():
                if param.requires_grad:
                    found[str(param.dtype)] = found.get(str(param.dtype), 0) + 1
                    if param.dtype != torch.float32:
                        param.data = param.data.to(torch.float32)
            print("trainable dtypes before optimizer:", found)
            assert all(p.dtype == torch.float32 for p in self.model.parameters() if p.requires_grad)
            return super().create_optimizer(*args, **kwargs)

        # Avoid an 8192 x 262K-vocabulary logits tensor: batch one, assistant labels only.
        def compute_loss(self, model, inputs, return_outputs=False, **kwargs):
            labels = inputs.pop("labels")
            assert labels.shape[0] == 1
            indices = torch.nonzero(labels[0, 1:] != -100, as_tuple=True)[0]
            assert len(indices) > 0
            outputs = model(**inputs, logits_to_keep=indices)
            loss = torch.nn.functional.cross_entropy(outputs.logits[0].float(), labels[0, indices + 1])
            return (loss, outputs) if return_outputs else loss

    trainer = CompletionTrainer(model=model, args=args, train_dataset=train, eval_dataset=val,
                         processing_class=tokenizer, callbacks=[TimeBudget(), ProgressLog(), TimedCheckpoint()])

    resume = find_resume_checkpoint()
    print("resume from:", resume or "none (fresh start)", flush=True)
    trainer.train(resume_from_checkpoint=resume)
    metrics = trainer.evaluate()
    trainer.save_model(str(OUT / "adapter"))
    tokenizer.save_pretrained(OUT / "adapter")
    (OUT / "eval-metrics.json").write_text(json.dumps(metrics, indent=2))

    # %%
    # Generate RAW held-out insights. The Bun evaluator applies the same hardcoded checker
    # the teacher had to pass, and reports acceptance and latency.
    model.eval()
    model.gradient_checkpointing_disable()
    model.config.use_cache = True
    with (OUT / "generations.jsonl").open("w") as stream:
        for gen_index, row in enumerate(test_rows):
            if gen_index % 5 == 0:
                progress("generate", done=gen_index, of=len(test_rows))
            prompt = tokenizer.apply_chat_template(row["messages"][:-1], tokenize=False, add_generation_prompt=True, enable_thinking=False)
            inputs = tokenizer(prompt, return_tensors="pt", add_special_tokens=False).to("cuda")
            budget = GEN_TOKENS
            began = time.monotonic()
            record = {"id": row["id"], "text": "", "elapsedMs": 0}
            if inputs.input_ids.shape[-1] + budget > MAX_LENGTH:
                record["error"] = "Prompt plus generation budget exceeds runtime context"
            else:
                with torch.inference_mode():
                    output = model.generate(**inputs, max_new_tokens=budget, do_sample=True,
                          temperature=0.3, top_p=0.95, top_k=40, repetition_penalty=1.0,
                          eos_token_id=[stop_id, tokenizer.eos_token_id], pad_token_id=tokenizer.pad_token_id)
                torch.cuda.synchronize()
                record["text"] = tokenizer.decode(output[0, inputs.input_ids.shape[-1]:], skip_special_tokens=True).strip()
            record["elapsedMs"] = (time.monotonic() - began) * 1000
            stream.write(json.dumps(record) + "\n")
            stream.flush()
    # Copy the exact scored subset so the local scorer expects every generation ID.
    (OUT / "test-selection.json").write_text(json.dumps({"limit": MAX_TEST_ROWS, "rows": len(test_rows)}, indent=2))
else:
    # Export-only: the attached run already trained, evaluated and generated; carry its results over.
    RESULTS = ("eval-metrics.json", "generations.jsonl", "test-selection.json", "checkpoints.json")
    shutil.copytree(TRAINED_ADAPTER, OUT / "adapter", dirs_exist_ok=True, ignore=shutil.ignore_patterns(*RESULTS))
    for name in RESULTS:
        for d in (TRAINED_ADAPTER, TRAINED_ADAPTER.parent):
            if (d / name).exists():
                shutil.copy(d / name, OUT / name)
                break
    resolved_model_sha = "kaggle:" + KAGGLE_MODEL if LOCAL_MODEL else None
    progress("export", done=0, of=len(test_rows))

# %%
# Release quantized training state, then merge into a fresh FP16 CPU base.
# Never merge an adapter into its 4-bit training weights.
if TRAINED_ADAPTER is None:
    del trainer, model
gc.collect()
torch.cuda.empty_cache()
base = AutoModelForCausalLM.from_pretrained(MODEL_SOURCE, revision=MODEL_REVISION if LOCAL_MODEL else (resolved_model_sha or MODEL_REVISION),
            cache_dir=CACHE, dtype=torch.float16, device_map={"": "cpu"}, low_cpu_mem_usage=True)
merged = PeftModel.from_pretrained(base, OUT / "adapter").merge_and_unload()
merged_dir = Path("/tmp/luna-merged")
merged.save_pretrained(merged_dir, safe_serialization=True, max_shard_size="2GB")
tokenizer.save_pretrained(merged_dir)
# The tokenizer's original template is the one llama-server will apply.
assert (merged_dir / "chat_template.jinja").exists() or "chat_template" in json.loads((merged_dir / "tokenizer_config.json").read_text())
del base, merged
gc.collect()
torch.cuda.empty_cache()
from huggingface_hub import hf_hub_download, list_repo_files
license_dir = OUT / "license"
license_dir.mkdir(exist_ok=True)
LICENSE_NAMES = ("LICENSE", "LICENSE.TXT", "LICENSE.MD", "NOTICE", "NOTICE.TXT")
if LOCAL_MODEL:
    for src in LOCAL_MODEL.iterdir():
        if src.name.upper() in LICENSE_NAMES:
            shutil.copy(src, license_dir / src.name)
else:
    for filename in list_repo_files(MODEL_ID, revision=resolved_model_sha or MODEL_REVISION):
        if filename.upper() in LICENSE_NAMES:
            src = hf_hub_download(MODEL_ID, filename, revision=resolved_model_sha or MODEL_REVISION, cache_dir=CACHE)
            shutil.copy(src, license_dir / Path(filename).name)
if not any(license_dir.iterdir()):
    (license_dir / "LICENSE-NOTE.txt").write_text("Gemma 4 is released under the Apache License 2.0: https://www.apache.org/licenses/LICENSE-2.0\n")
(license_dir / "MODIFICATIONS.txt").write_text(
    "Luna LoRA SFT modified the base model weights. Merged and quantized Q4_K_M.\n"
    + "Base: " + MODEL_ID + " at " + str(resolved_model_sha) + "\n"
    + "Training provenance: manifest.json and run.json. Retain the base license/notices.\n")
shutil.copy(DATA_DIR / "manifest.json", OUT / "manifest.json")
llama_sha = None
progress("export", done=len(test_rows), of=len(test_rows))
if EXPORT_GGUF:
    llama_dir = Path("/tmp/luna-llama.cpp")
    subprocess.run(["git", "clone", "--depth", "1", "--no-checkout",
                    "https://github.com/ggml-org/llama.cpp", str(llama_dir)], check=True)
    subprocess.run(["git", "-C", str(llama_dir), "fetch", "--depth", "1", "origin", LLAMA_REF], check=True)
    llama_sha = subprocess.check_output(["git", "-C", str(llama_dir), "rev-parse", "FETCH_HEAD"], text=True).strip()
    subprocess.run(["git", "-C", str(llama_dir), "checkout", "--detach", llama_sha], check=True)
    # Convert with this same Python: it already has torch, numpy, sentencepiece, safetensors, protobuf
    # and the transformers 5.10.1 that saved the merged model, and the converter loads gguf from its
    # own gguf-py folder. Its requirements file would pin transformers 4.57, which cannot read those
    # tokenizer files (and a separate venv cannot bootstrap pip on Kaggle's Debian Python).
    export_python = sys.executable
    subprocess.run(["cmake", "-S", str(llama_dir), "-B", str(llama_dir / "build"),
                    "-DGGML_CUDA=OFF", "-DGGML_NATIVE=OFF", "-DLLAMA_CURL=OFF",
                    "-DLLAMA_BUILD_TESTS=OFF"], check=True)
    subprocess.run(["cmake", "--build", str(llama_dir / "build"), "--target", "llama-quantize", "-j", "2"], check=True)
    listed = subprocess.run([export_python, str(llama_dir / "convert_hf_to_gguf.py"), "--print-supported-models"],
                            stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
    if listed.returncode != 0:
        print(listed.stdout[-4000:], flush=True)  # Show why the converter could not start.
        raise RuntimeError("convert_hf_to_gguf.py failed to start; its output is printed above")
    supported = listed.stdout
    if "Gemma4" not in supported:
        raise RuntimeError("Pinned llama.cpp lacks Gemma4 conversion; update LLAMA_REF inside Kaggle")
    f16 = Path("/tmp/luna-f16.gguf")
    subprocess.run([export_python, str(llama_dir / "convert_hf_to_gguf.py"), str(merged_dir),
                    "--outfile", str(f16), "--outtype", "f16"], check=True)
    shutil.rmtree(merged_dir)  # Free ~15 GB of /tmp before quantizing.
    gguf = OUT / "luna-gemma4-insights-E4B-Q4_K_M.gguf"
    subprocess.run([str(llama_dir / "build/bin/llama-quantize"), str(f16), str(gguf), "Q4_K_M"], check=True)
    gguf_sha = hashlib.file_digest(gguf.open("rb"), "sha256").hexdigest()
    f16.unlink()
    # Adapter + GGUF are durable outputs; intermediate HF weights and caches remain /tmp.
    shutil.rmtree(llama_dir)
(OUT / "Modelfile").write_text("FROM ./luna-gemma4-insights-E4B-Q4_K_M.gguf\nPARAMETER num_ctx 4096\n")
run = {"model": MODEL_ID, "modelRevision": resolved_model_sha, "llamaCppRevision": llama_sha,
       "ggufSha256": gguf_sha if EXPORT_GGUF else None,
       "seed": SEED, "maxLength": MAX_LENGTH, "maxSteps": args.max_steps if TRAINED_ADAPTER is None else None,
       "reusedAdapter": str(TRAINED_ADAPTER) if TRAINED_ADAPTER else None,
       "trainRows": len(train), "valRows": len(val), "droppedForLength": dropped,
       "testRows": len(test_rows), "trainingAndEvalSeconds": time.monotonic() - start,
       "gpu": torch.cuda.get_device_name() if torch.cuda.is_available() else "cpu", "datasetFingerprint": manifest["fingerprint"],
       "versions": {p: importlib.metadata.version(p) for p in ("torch", "transformers", "trl", "peft", "datasets", "accelerate")}}
(OUT / "run.json").write_text(json.dumps(run, indent=2))
size = sum(p.stat().st_size for p in OUT.rglob("*") if p.is_file())
if size > 19 * 1000**3:
    raise RuntimeError("Outputs exceed safety margin below Kaggle's 20 GB budget")
print(json.dumps(run, indent=2))
print("Download luna-output/: adapter/, Q4_K_M GGUF, license/, generations.jsonl, run.json.")
progress("done")
