"""Leela -> SmolLM3 bridge, domain adaptation ("Pawn"), on Kaggle T4s.

Replicates section 3.2 of Bhaskar, Cheng & Chen, "Language Models that Play Chess and Explain Their
Moves" (arXiv:2610.03695v1):
  * encoder: Leela Chess Zero BT5-1024x15x32h, frozen. All 16 hidden states (input embedding plus 15
    layers) of the 64 square tokens, un-flipped so index 0 is always a1, plus learned square and
    side-to-move embeddings (ours: attention ignores key order, and our text names absolute squares).
  * decoder: SmolLM3-3B, frozen.
  * bridge: 16 Flamingo-style gated cross-attention blocks; block i reads encoder state i and sits
    before decoder layer 2i. Trained, with 77 new square/piece token embeddings.
  * curriculum: static-current -> dynamic-current -> static-future -> dynamic-future, each stage
    early-stopped on validation loss and started from the previous stage's best weights.

Scaled to a Kaggle T4 pair: fp16 instead of bf16, 8-bit AdamW, an effective batch of 64 instead of
256, and a time budget split across stages in the paper's step ratio (50K:60K:30K:100K).

The cross-attention block follows the authors' Apache-2.0 release (github.com/queen-project/queen,
models/flamingo.py); the Leela weights and their loader come from their Hugging Face release
princeton-nlp/queen_pawn-8 (lc0/ only; the trained Queen weights are not used).

Outputs under /kaggle/working/bridge-output: bridge.safetensors (fp16), generations-stage*.jsonl
(scored locally by finetune/bridge/score.ts), run.json and the log.
"""
import gc
import json
import math
import os
import subprocess
import sys
import time
from pathlib import Path

RUN_STARTED = time.monotonic()
OUT = Path("/kaggle/working/bridge-output")
OUT.mkdir(parents=True, exist_ok=True)

CFG = {
    "decoder": "HuggingFaceTB/SmolLM3-3B",
    "encoder_repo": "princeton-nlp/queen_pawn-8",
    "n_xattn": 16,
    "ffn_mult": 2,             # paper: FFN hidden = 2 x decoder dim, relu^2
    "alpha_init": 1.0,         # authors' default: W_O zero-init, gate open
    "rows_per_gpu": 32,        # x 2 GPUs -> effective 64
    # (micro-batch, decoder gradient checkpointing): the startup benchmark picks the fastest that fits.
    "batch_options": [[4, True], [8, True], [16, True], [32, True], [4, False], [8, False]],
    "memory_margin_gib": 0.8,
    "loss_chunk": 128,         # answer tokens scored against the 128K vocabulary at a time
    "min_stage1_exact": 0.5,   # stop after stage 1 if the bridge cannot read the board yet
    "stage_lr": [1e-4, 8e-5, 7.5e-5, 2e-4],
    "stage_share": [50, 60, 30, 100],
    "embed_lr_mult": 0.1,
    "warmup": 0.05,
    "final_lr_frac": 0.05,
    "train_hours": float(os.environ.get("BRIDGE_TRAIN_HOURS", "10.0")),
    "eval_every_minutes": 20,
    "patience": 3,
    "checkpoint_minutes": 30,
    "max_new_tokens": 160,
}


def sh(cmd):
    print("+", cmd, flush=True)
    subprocess.run(cmd, shell=True, check=True)


IS_LEAD = True


def progress(phase, **fields):
    if not IS_LEAD:
        return
    print("LUNA_PROGRESS " + json.dumps({"phase": phase, "elapsed": round(time.monotonic() - RUN_STARTED), **fields}), flush=True)


def find_dataset():
    for m in sorted(Path("/kaggle/input").rglob("manifest.json"), key=lambda p: len(p.parts)):
        try:
            if json.loads(m.read_text()).get("schema") == "luna.bridge.v1":
                return m.parent
        except Exception:
            pass
    raise SystemExit("no luna.bridge.v1 dataset attached")


def find_previous_run():
    """An earlier run's output attached to this kernel (`kaggle.ts push --resume`), or None."""
    for f in sorted(Path("/kaggle/input").rglob("bridge.safetensors")):
        if (f.parent / "run.json").exists():
            return f.parent
    return None


def read_jsonl(path):
    return [json.loads(line) for line in Path(path).read_text().splitlines() if line.strip()]


# ---------------------------------------------------------------- model pieces (built after installs)

def build_modules(torch, nn, F):
    class XAttn(nn.Module):
        """Gated cross-attention + gated relu^2 FFN (Flamingo; authors' DenseXAttn defaults)."""

        def __init__(self, enc_dim, dec_dim, n_heads=16, ffn_mult=2, alpha_init=1.0):
            super().__init__()
            self.n_heads, self.head_dim = n_heads, dec_dim // n_heads
            self.W_Q = nn.Linear(dec_dim, dec_dim, bias=False)
            self.W_K = nn.Linear(enc_dim, dec_dim, bias=False)
            self.W_V = nn.Linear(enc_dim, dec_dim, bias=False)
            self.W_O = nn.Linear(dec_dim, dec_dim, bias=False)
            nn.init.zeros_(self.W_O.weight)
            self.alpha_attn = nn.Parameter(torch.tensor([alpha_init]))
            self.alpha_ffn = nn.Parameter(torch.tensor([alpha_init]))
            self.norm_y, self.norm_x, self.norm_ffn = nn.LayerNorm(dec_dim), nn.LayerNorm(enc_dim), nn.LayerNorm(dec_dim)
            self.fc1 = nn.Linear(dec_dim, ffn_mult * dec_dim, bias=False)
            self.fc2 = nn.Linear(ffn_mult * dec_dim, dec_dim, bias=False)

        def forward(self, y, x, where):
            B, S, _ = y.shape
            q = self.W_Q(self.norm_y(y)).view(B, S, self.n_heads, self.head_dim).transpose(1, 2)
            xn = self.norm_x(x) + where
            k = self.W_K(xn).view(B, x.shape[1], self.n_heads, self.head_dim).transpose(1, 2)
            v = self.W_V(xn).view(B, x.shape[1], self.n_heads, self.head_dim).transpose(1, 2)
            a = F.scaled_dot_product_attention(q, k, v).transpose(1, 2).reshape(B, S, -1)
            y = y + torch.tanh(self.alpha_attn) * self.W_O(a)
            h = F.relu(self.fc1(self.norm_ffn(y))).square()
            return y + torch.tanh(self.alpha_ffn) * self.fc2(h)

    class Bridge(nn.Module):
        def __init__(self, enc_dim, dec_dim, n_new, cfg):
            super().__init__()
            self.xattn = nn.ModuleList([XAttn(enc_dim, dec_dim, ffn_mult=cfg["ffn_mult"], alpha_init=cfg["alpha_init"]) for _ in range(cfg["n_xattn"])])
            # Attention ignores the order of its 64 keys, so un-flipping Black's board tells it nothing by
            # itself: without these, Leela's side-to-move features name the mirrored square for Black.
            # (The authors avoid this with side-to-move square tokens; our text uses absolute squares.)
            self.square_embed = nn.Parameter(torch.randn(64, enc_dim) * 0.5)
            self.turn_embed = nn.Parameter(torch.randn(2, enc_dim) * 0.5)
            self.new_embed = nn.Embedding(n_new, dec_dim)
            self.new_head = nn.Linear(dec_dim, n_new, bias=False)

    return XAttn, Bridge


def main(rank, world):
    import torch
    import torch.distributed as dist
    import torch.nn as nn
    import torch.nn.functional as F
    from huggingface_hub import snapshot_download
    from safetensors.torch import load_file, save_file
    from torch.utils.checkpoint import checkpoint
    from transformers import AutoModelForCausalLM, AutoTokenizer

    global IS_LEAD
    IS_LEAD = rank == 0
    distributed = world > 1
    if distributed:
        import datetime
        os.environ.setdefault("MASTER_ADDR", "127.0.0.1")
        os.environ.setdefault("MASTER_PORT", "29511")
        dist.init_process_group("nccl", rank=rank, world_size=world, timeout=datetime.timedelta(minutes=90))
    torch.cuda.set_device(rank)
    dev = torch.device("cuda", rank)
    lead = rank == 0
    log = (lambda *a: print(*a, flush=True)) if lead else (lambda *a: None)
    torch.manual_seed(1234 + rank)

    data_dir = find_dataset()
    manifest = json.loads((data_dir / "manifest.json").read_text())
    special = manifest["specialTokens"]

    # ---------------- encoder: Leela BT5, frozen, fp16
    enc_dir = Path(snapshot_download(CFG["encoder_repo"], allow_patterns=["lc0/*"])) / "lc0"
    # Import the released loader directly: AutoModel's remote-code path tries to copy a weights.py
    # helper that the release does not ship (it is only used to convert raw lc0 .pb.gz files).
    import importlib.util
    spec = importlib.util.spec_from_file_location("lc0_hf_model", enc_dir / "hf_model.py")
    enc_module = importlib.util.module_from_spec(spec)
    sys.modules["lc0_hf_model"] = enc_module
    spec.loader.exec_module(enc_module)
    encoder = enc_module.Lc0Bt4HFModel.from_pretrained(enc_dir, torch_dtype=torch.float32).half().to(dev).eval()
    for p in encoder.parameters():
        p.requires_grad_(False)
    log(f"Leela encoder: {sum(b.numel() for b in encoder.buffers()) / 1e6:.0f}M weights, {encoder.config.num_encoders} layers")
    encode_planes = enc_module._encode_classical_112_planes
    black_idx = torch.tensor([s ^ 56 for s in range(64)], device=dev)

    @torch.no_grad()
    def encoder_states(fens):
        planes = torch.stack([encode_planes(f, None) for f in fens]).to(dev, torch.float16)
        captured = []
        orig = encoder._forward_encoder

        def wrapped(x, layer):
            if not captured:
                captured.append(x)
            out = orig(x, layer)
            captured.append(out)
            return out

        encoder._forward_encoder = wrapped
        try:
            encoder(input_planes=planes, return_dict=True)
        finally:
            del encoder._forward_encoder
        h = torch.stack(captured, dim=1)  # (B, 16, 64, 1024), side-to-move POV
        black = torch.tensor([f.split()[1] == "b" for f in fens], device=dev)
        if black.any():
            h[black] = h[black][:, :, black_idx, :]  # absolute squares: index 0 is a1
        return h

    # ---------------- decoder: SmolLM3-3B, frozen, fp16
    tok = AutoTokenizer.from_pretrained(CFG["decoder"])
    base_len = len(tok)
    tok.add_tokens(special, special_tokens=True)
    decoder = AutoModelForCausalLM.from_pretrained(CFG["decoder"], torch_dtype=torch.float16, attn_implementation="sdpa").to(dev)
    decoder.eval()
    for p in decoder.parameters():
        p.requires_grad_(False)
    embed = decoder.get_input_embeddings()
    V = embed.num_embeddings
    dec_dim = decoder.config.hidden_size
    n_layers = decoder.config.num_hidden_layers
    positions = [2 * i for i in range(CFG["n_xattn"])]
    assert positions[-1] < n_layers
    im_end = tok.convert_tokens_to_ids("<|im_end|>")

    XAttn, Bridge = build_modules(torch, nn, F)
    bridge = Bridge(1024, dec_dim, len(special), CFG).to(dev)
    # Semantic init of the new tokens (authors' recipe): squares = mean(file char, rank char), pieces = mean(color, piece word).
    with torch.no_grad():
        W = embed.weight.float()

        def mean_of(text):
            return W[tok(text, add_special_tokens=False)["input_ids"]].mean(0)

        names = {"P": "pawn", "N": "knight", "B": "bishop", "R": "rook", "Q": "queen", "K": "king"}
        for i, t in enumerate(special):
            body = t[1:-1]
            if body == "empty":
                v = mean_of(" empty")
            elif len(body) == 2 and body[0] in "wb" and body[1] in names:
                v = (mean_of(" white" if body[0] == "w" else " black") + mean_of(" " + names[body[1]])) / 2
            else:
                v = (mean_of(body[0]) + mean_of(body[1])) / 2
            bridge.new_embed.weight[i] = v
            bridge.new_head.weight[i] = v
    n_params = sum(p.numel() for p in bridge.parameters())
    log(f"bridge params {n_params / 1e6:.1f}M on {world} GPU(s); new tokens {len(special)}; decoder vocab {V}")

    state = {"enc": None, "black": None}

    def set_boards(rows):
        fens = [r["fen"] for r in rows]
        state["enc"] = encoder_states(fens)
        state["black"] = torch.tensor([int(f.split()[1] == "b") for f in fens], device=dev)

    def make_hook(i):
        def hook(module, args, kwargs):
            hs = args[0] if args else kwargs["hidden_states"]
            where = bridge.square_embed + bridge.turn_embed[state["black"]].unsqueeze(1)
            out = bridge.xattn[i](hs, state["enc"][:, i], where)
            if args:
                return (out,) + tuple(args[1:]), kwargs
            kwargs["hidden_states"] = out
            return args, kwargs
        return hook

    # Checkpointing is active only in train mode (SmolLM3 has no dropout, so the mode changes nothing else).
    decoder.gradient_checkpointing_enable(gradient_checkpointing_kwargs={"use_reentrant": False})
    decoder.eval()
    layers = decoder.model.layers
    for i, pos in enumerate(positions):
        layers[pos].register_forward_pre_hook(make_hook(i), with_kwargs=True)

    def to_model_ids(ids):
        # Tokenizer ids of added tokens start at base_len; the model puts them after its own vocab V.
        return [i - base_len + V if i >= base_len else i for i in ids]

    def embed_ids(ids):
        new = ids >= V
        h = embed(ids.clamp(max=V - 1))
        n = bridge.new_embed((ids - V).clamp(min=0)).to(h.dtype)
        return torch.where(new.unsqueeze(-1), n, h)

    def logits_of(h):
        return torch.cat([decoder.lm_head(h).float(), bridge.new_head(h.float())], dim=-1)

    def prompt_ids(row):
        text = f"<|im_start|>user\n{row['prompt']}<|im_end|>\n<|im_start|>assistant\n"
        return to_model_ids(tok(text, add_special_tokens=False)["input_ids"])

    def answer_ids(row):
        return to_model_ids(tok(row["answer"], add_special_tokens=False)["input_ids"]) + [im_end]

    def batch_of(rows):
        seqs, labels = [], []
        for r in rows:
            p, a = prompt_ids(r), answer_ids(r)
            seqs.append(p + a)
            labels.append([0] * len(p) + [1] * len(a))
        L = max(map(len, seqs))
        ids = torch.full((len(rows), L), im_end, dtype=torch.long)
        mask = torch.zeros((len(rows), L), dtype=torch.long)
        lab = torch.zeros((len(rows), L), dtype=torch.bool)
        for j, (s, l) in enumerate(zip(seqs, labels)):
            ids[j, :len(s)] = torch.tensor(s)
            mask[j, :len(s)] = 1
            lab[j, :len(s)] = torch.tensor(l, dtype=torch.bool)
        return ids.to(dev), mask.to(dev), lab.to(dev)

    def chunk_loss(h, targets):
        return F.cross_entropy(logits_of(h), targets, reduction="sum")

    def loss_of(rows):
        ids, mask, lab = batch_of(rows)
        set_boards(rows)
        with torch.autocast("cuda", dtype=torch.float16):
            h = decoder.model(inputs_embeds=embed_ids(ids), attention_mask=mask, use_cache=False).last_hidden_state
            sel = lab[:, 1:]
            hs = h[:, :-1][sel]
            targets = ids[:, 1:][sel]
            # Full-vocabulary float logits for a whole batch take gigabytes: keep only one chunk alive at a time.
            size = CFG["loss_chunk"]
            parts = [checkpoint(chunk_loss, hs[i:i + size], targets[i:i + size], use_reentrant=False) for i in range(0, len(targets), size)]
            loss = torch.stack(parts).sum() / len(targets)
        return loss, int(sel.sum())

    @torch.no_grad()
    def generate(rows):
        """Greedy, batched, left-padded, with the decoder's KV cache (cross-attention needs no cache)."""
        prompts = [prompt_ids(r) for r in rows]
        L = max(map(len, prompts))
        ids = torch.full((len(rows), L), im_end, dtype=torch.long, device=dev)
        mask = torch.zeros((len(rows), L), dtype=torch.long, device=dev)
        for j, p in enumerate(prompts):
            ids[j, L - len(p):] = torch.tensor(p, device=dev)
            mask[j, L - len(p):] = 1
        set_boards(rows)
        pos = (mask.cumsum(-1) - 1).clamp(min=0)
        out_tokens = [[] for _ in rows]
        done = torch.zeros(len(rows), dtype=torch.bool, device=dev)
        with torch.autocast("cuda", dtype=torch.float16):
            o = decoder.model(inputs_embeds=embed_ids(ids), attention_mask=mask, position_ids=pos, use_cache=True)
            past, h = o.past_key_values, o.last_hidden_state[:, -1]
            for _ in range(CFG["max_new_tokens"]):
                nxt = logits_of(h).argmax(-1)
                for j in range(len(rows)):
                    if not done[j]:
                        if int(nxt[j]) == im_end:
                            done[j] = True
                        else:
                            out_tokens[j].append(int(nxt[j]))
                if bool(done.all()):
                    break
                mask = torch.cat([mask, torch.ones((len(rows), 1), dtype=mask.dtype, device=dev)], dim=1)
                pos = pos[:, -1:] + 1
                o = decoder.model(inputs_embeds=embed_ids(nxt.unsqueeze(1)), attention_mask=mask, position_ids=pos, past_key_values=past, use_cache=True)
                past, h = o.past_key_values, o.last_hidden_state[:, -1]
        inv = {V + k: base_len + k for k in range(len(special))}
        # Token by token, so adjacent square/piece tokens stay glued exactly as trained.
        return ["".join(tok.decode([inv.get(t, t)], skip_special_tokens=False) for t in ts) for ts in out_tokens]

    # ---------------- optimizer
    import bitsandbytes as bnb

    def groups(lr):
        emb = [bridge.new_embed.weight, bridge.new_head.weight]
        rest = [p for n, p in bridge.named_parameters() if not n.startswith("new_")]
        return [{"params": rest, "lr": lr, "base_lr": lr}, {"params": emb, "lr": lr * CFG["embed_lr_mult"], "base_lr": lr * CFG["embed_lr_mult"]}]

    flat_params = [p for p in bridge.parameters()]

    # Continue an earlier run: its best weights, minus the stages it finished.
    history = []
    previous = find_previous_run()
    if previous is not None:
        bridge.load_state_dict({k: v.float() for k, v in load_file(str(previous / "bridge.safetensors")).items()})
        history = json.loads((previous / "run.json").read_text())["history"]
        log(f"resuming from {previous}: finished {[h['stage'] for h in history] or 'no stage'}")

    # Each rank draws its own random weights, and averaged gradients only make sense on identical models.
    if distributed:
        with torch.no_grad():
            for p in flat_params:
                dist.broadcast(p, 0)

    def check_in_sync(when):
        if not distributed:
            return
        mine = torch.stack([p.detach().double().sum() for p in flat_params] + [p.detach().double().square().sum() for p in flat_params])
        lead_sums = mine.clone()
        dist.broadcast(lead_sums, 0)
        gap = ((mine - lead_sums).abs() / lead_sums.abs().clamp(min=1.0)).max()
        dist.all_reduce(gap, op=dist.ReduceOp.MAX)
        log(f"weights across GPUs {when}: largest relative gap {float(gap):.1e}")
        if not float(gap) < 1e-3:
            raise SystemExit(f"the GPUs hold different bridge weights {when}")

    def allreduce_grads():
        if not distributed:
            return
        grads = [p.grad for p in flat_params if p.grad is not None]
        for chunk_start in range(0, len(grads), 16):
            chunk = grads[chunk_start:chunk_start + 16]
            flat = torch.cat([g.reshape(-1) for g in chunk]).to(torch.float16)
            dist.all_reduce(flat)
            flat = flat.float() / world
            off = 0
            for g in chunk:
                n = g.numel()
                g.copy_(flat[off:off + n].view_as(g))
                off += n

    def sync_flag(value):
        if not distributed:
            return value
        t = torch.tensor([1 if value else 0], device=dev)
        dist.broadcast(t, 0)
        return bool(t.item())

    def sync_int(value):
        if not distributed:
            return value
        t = torch.tensor([value], device=dev, dtype=torch.long)
        dist.broadcast(t, 0)
        return int(t.item())

    def mean_across(x):
        if not distributed:
            return x
        t = torch.tensor([x], device=dev, dtype=torch.float64)
        dist.all_reduce(t)
        return float(t.item()) / world

    @torch.no_grad()
    def val_loss(rows):
        mine = rows[rank::world]
        total, count = 0.0, 0
        for b in range(0, len(mine), 8):
            loss, n = loss_of(mine[b:b + 8])
            total += float(loss) * n
            count += n
        return mean_across(total / max(count, 1))

    def save_bridge(path):
        sd = {k: v.detach().half().contiguous().cpu() for k, v in bridge.state_dict().items()}
        save_file(sd, str(path))

    def write_run():
        (OUT / "run.json").write_text(json.dumps({"config": CFG, "world": world, "history": history}, indent=2))

    def run_tests(stage_names, label):
        if not lead:
            return 0.0
        decoder.eval()  # generation needs the KV cache, which checkpointing turns off
        passed = asked = 0
        for name in stage_names:
            rows = read_jsonl(data_dir / f"{name}-test.jsonl")
            out = []
            for b in range(0, len(rows), 16):
                chunk = rows[b:b + 16]
                for r, text in zip(chunk, generate(chunk)):
                    out.append({"id": r["id"], "stage": r["stage"], "task": r["task"], "check": r["check"], "output": text})
                progress("test", stage=name, done=len(out), of=len(rows))
            (OUT / f"generations-{name}{label}.jsonl").write_text("".join(json.dumps(o) + "\n" for o in out))
            exact = sum(o["output"].strip() == next(r["answer"] for r in rows if r["id"] == o["id"]).strip() for o in out)
            log(f"{name}{label}: exact-text {exact}/{len(out)}")
            passed, asked = passed + exact, asked + len(out)
        return passed / max(asked, 1)

    def free_memory():
        gc.collect()
        torch.cuda.empty_cache()
        torch.cuda.reset_peak_memory_stats(dev)

    def accumulate(rows, micro):
        """Forward and backward over this GPU's rows; gradients stay local until allreduce_grads."""
        total = 0.0
        for b in range(0, len(rows), micro):
            part = rows[b:b + micro]
            loss, _ = loss_of(part)
            scaler.scale(loss * len(part) / len(rows)).backward()
            total += float(loss.detach()) * len(part) / len(rows)
        return total

    # ---------------- self-test: pick a batch layout on the longest rows of any stage, then generate
    stages = manifest["stages"]
    n_rows = CFG["rows_per_gpu"]
    everything = [r for st in stages for r in read_jsonl(data_dir / f"{st['name']}-train.jsonl")]
    everything.sort(key=lambda r: len(r["prompt"]) + len(r["answer"]), reverse=True)
    longest = sorted(everything[:200], key=lambda r: len(prompt_ids(r)) + len(answer_ids(r)), reverse=True)[:n_rows]
    del everything
    typical = read_jsonl(data_dir / "stage1-train.jsonl")[:n_rows]
    scaler = torch.amp.GradScaler("cuda")
    total_gib = torch.cuda.get_device_properties(dev).total_memory / 2**30
    layout, best_seconds = None, float("inf")
    for micro, ckpt in CFG["batch_options"]:
        moments = None
        free_memory()
        resident = torch.cuda.memory_allocated(dev) / 2**30
        decoder.train(ckpt)
        fits, seconds, first = True, 0.0, float("nan")
        try:
            # Stands in for AdamW8bit's two one-byte moments, which are resident during real steps.
            moments = torch.zeros(int(2.1 * n_params), dtype=torch.uint8, device=dev)
            first = accumulate(longest, micro)
            bridge.zero_grad(set_to_none=True)
            t0 = time.monotonic()
            accumulate(typical, micro)
            torch.cuda.synchronize(dev)
            seconds = time.monotonic() - t0
        except torch.OutOfMemoryError:
            fits = False
        bridge.zero_grad(set_to_none=True)
        peak = torch.cuda.max_memory_allocated(dev) / 2**30
        fits = fits and peak <= total_gib - CFG["memory_margin_gib"]
        # Every GPU must fit it and all must agree on the choice.
        fits = mean_across(float(fits)) > 0.999
        seconds = mean_across(seconds)
        log(f"layout micro {micro} checkpointing {ckpt}: fits {fits}; resident {resident:.2f}, peak {peak:.2f} of {total_gib:.1f} GiB; "
            f"{seconds:.2f} s per {n_rows} rows; loss {first:.3f}")
        if fits and not math.isfinite(first):
            raise SystemExit("non-finite loss in fp16 self-test")
        if fits and seconds < best_seconds:
            layout, best_seconds = (micro, ckpt), seconds
    if layout is None:
        raise SystemExit("no batch layout fits in GPU memory")
    moments = None
    free_memory()
    check_in_sync("at the start")
    micro, ckpt = layout
    log(f"using micro {micro}, checkpointing {ckpt}")
    if lead:
        decoder.eval()
        log("self-test generation:", generate(read_jsonl(data_dir / "stage1-val.jsonl")[:2]))

    # ---------------- curriculum
    budget = CFG["train_hours"] * 3600
    train_start = time.monotonic()
    shares = CFG["stage_share"]
    step_global = 0
    finished = {h["stage"] for h in history}
    for si, st in enumerate(stages):
        name = st["name"]
        if name in finished:
            continue
        train_rows = read_jsonl(data_dir / f"{name}-train.jsonl")
        val_rows = read_jsonl(data_dir / f"{name}-val.jsonl")
        remaining = budget - (time.monotonic() - train_start)
        stage_seconds = remaining * shares[si] / sum(shares[si:])
        lr = CFG["stage_lr"][si]
        per_step = n_rows * world
        # Estimate steps from the time budget once the first steps are timed; start with one epoch.
        max_steps = max(1, len(train_rows) // per_step)
        # Drop the previous stage's optimizer state before allocating this one (v2 ran out of memory here).
        opt = None
        free_memory()
        decoder.train(ckpt)
        opt = bnb.optim.AdamW8bit(groups(lr), betas=(0.9, 0.95), weight_decay=0.0)
        mine = train_rows[rank::world]
        cursor = 0
        best, best_state, bad, step = float("inf"), None, 0, 0
        stage_start = time.monotonic()
        last_eval = stage_start
        v0 = val_loss(val_rows)
        log(f"== {name} ({st['stage']}): {len(train_rows)} rows, lr {lr}, budget {stage_seconds / 3600:.2f} h, val loss {v0:.4f}")
        progress("train", stage=name, step=0, max_steps=max_steps, eval_loss=v0)
        timed = False
        while True:
            # LR: linear warmup then cosine to final_lr_frac of peak, over max_steps.
            frac = step / max_steps
            w = CFG["warmup"]
            scale = (step + 1) / (w * max_steps + 1) if frac < w else CFG["final_lr_frac"] + (1 - CFG["final_lr_frac"]) * 0.5 * (1 + math.cos(math.pi * min(1.0, (frac - w) / (1 - w))))
            for g in opt.param_groups:
                g["lr"] = g["base_lr"] * min(1.0, scale)
            if cursor + n_rows > len(mine):
                cursor = 0
            total = accumulate(mine[cursor:cursor + n_rows], micro)
            cursor += n_rows
            allreduce_grads()
            scaler.unscale_(opt)
            gn = torch.nn.utils.clip_grad_norm_(bridge.parameters(), 1.0)
            scaler.step(opt)
            scaler.update()
            opt.zero_grad(set_to_none=True)
            step += 1
            step_global += 1
            elapsed = time.monotonic() - stage_start
            if not timed and step == 20:
                # Fit the schedule to the stage's time budget.
                max_steps = sync_int(max(step + 1, int(stage_seconds / (elapsed / step))))
                timed = True
                log(f"{name}: {elapsed / step:.2f} s/step ({per_step / (elapsed / step):.1f} rows/s) -> {max_steps} steps")
            if step % 5 == 0:
                progress("train", stage=name, step=step, max_steps=max_steps, loss=round(total, 4), learning_rate=opt.param_groups[0]["lr"], grad_norm=round(float(gn), 3))
            stop = False
            # Every rank must take the same branch: val_loss is a collective.
            if sync_flag(time.monotonic() - last_eval > CFG["eval_every_minutes"] * 60 or step >= max_steps or elapsed > stage_seconds):
                last_eval = time.monotonic()
                check_in_sync(f"at {name} step {step}")
                v = val_loss(val_rows)
                progress("eval", stage=name, step=step, max_steps=max_steps, eval_loss=v)
                log(f"{name} step {step}/{max_steps}: train {total:.4f} val {v:.4f}")
                if v < best - 1e-4:
                    best, bad = v, 0
                    best_state = {k: t.detach().clone().cpu() for k, t in bridge.state_dict().items()}
                    if lead:
                        save_bridge(OUT / "bridge.safetensors")
                        write_run()
                        print("LUNA_CHECKPOINT " + json.dumps({"step": step_global, "stage": name, "eval_loss": v}), flush=True)
                else:
                    bad += 1
                stop = bad >= CFG["patience"] or step >= max_steps or elapsed > stage_seconds
            if sync_flag(stop):
                break
        if best_state is not None:
            bridge.load_state_dict(best_state)
        history.append({"stage": name, "steps": step, "best_val_loss": best, "hours": round((time.monotonic() - stage_start) / 3600, 2)})
        if lead:
            save_bridge(OUT / "bridge.safetensors")  # this stage's best weights
            write_run()
        log(f"{name}: peak memory {torch.cuda.max_memory_allocated(dev) / 2**30:.2f} of {total_gib:.1f} GiB")
        score = run_tests([name], "")
        if distributed:
            dist.barrier()
        if si == 0 and sync_flag(score < CFG["min_stage1_exact"]):
            log(f"stopping: stage 1 exact-text {score:.0%} is below {CFG['min_stage1_exact']:.0%}; later stages build on it")
            stages = stages[:1]
            break

    if lead:
        save_bridge(OUT / "bridge.safetensors")
        (OUT / "tokens.json").write_text(json.dumps({"special": special, "base_len": base_len, "decoder_vocab": V, "positions": positions}))
    # Forgetting check: all four tests with the final weights.
    run_tests([s["name"] for s in stages], "-final")
    progress("done")
    if distributed:
        dist.barrier()
        dist.destroy_process_group()


if __name__ == "__main__":
    os.environ.setdefault("PYTORCH_CUDA_ALLOC_CONF", "expandable_segments:True")  # inherited by both ranks
    sh(f"{sys.executable} -m pip install -q chess==1.11.2 transformers==4.57.6 bitsandbytes safetensors huggingface_hub")
    from huggingface_hub import snapshot_download
    snapshot_download(CFG["decoder"])  # once, before the ranks start
    snapshot_download(CFG["encoder_repo"], allow_patterns=["lc0/*"])
    import torch
    world = torch.cuda.device_count()
    print(f"GPUs: {world} x {torch.cuda.get_device_name(0) if world else 'none'}", flush=True)
    if world == 0:
        raise SystemExit("needs a GPU")
    if world == 1:
        main(0, 1)
    else:
        import torch.multiprocessing as mp
        try:
            mp.spawn(main, args=(world,), nprocs=world, join=True)
        except Exception:
            # Kaggle only lets another run attach the output of a run that completed. With weights saved,
            # report the failure and exit cleanly so `kaggle.ts push --resume` can carry on from them.
            if not (OUT / "run.json").exists():
                raise
            import traceback
            traceback.print_exc()
            (OUT / "FAILED.txt").write_text(traceback.format_exc())
            print("LUNA_FAILED weights are saved; continue with: bun training/kaggle.ts push --recipe bridge --resume", flush=True)
