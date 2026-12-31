"""Luna's cloud: Stockfish for reviews and analysis, and the Luna model, on Modal.

    modal deploy cloud/luna_cloud.py        (see cloud/README.md)

Both servers sleep when nobody uses them, so they cost nothing then. Modal's proxy asks for a token before a request
reaches (or wakes) a container.
"""

import os
import subprocess
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

import modal

HERE = Path(__file__).parent
app = modal.App("luna-cloud")


def pins(path: str) -> dict[str, str]:
    """The phone build's own pin file, so the cloud and the phone run the same Stockfish."""
    file = HERE.parent / path
    if not file.exists():  # inside a container, where the image is already built
        return {}
    rows = (line.split("=", 1) for line in file.read_text().splitlines() if "=" in line and not line.startswith("#"))
    return {k.strip(): v.strip() for k, v in rows}


SF = pins("android/engine/stockfish.properties")
SF_COMMIT, SF_NET = SF.get("sf.commit", ""), SF.get("net.file", "")

# Official Stockfish, unmodified. The universal build picks the best code for whichever processor Modal gives us.
stockfish_image = (
    modal.Image.debian_slim(python_version="3.13")
    .apt_install("git", "make", "g++", "curl")
    .run_commands(
        "git init -q /sf && cd /sf && git fetch -q --depth 1 https://github.com/official-stockfish/Stockfish.git "
        f"{SF_COMMIT} && git checkout -q FETCH_HEAD",
        f"curl -fsSL -o /sf/src/{SF_NET} https://tests.stockfishchess.org/api/nn/{SF_NET}"
        f" && echo '{SF.get('net.sha256', '')}  /sf/src/{SF_NET}' | sha256sum -c",
        f"cd /sf/src && make -j8 build ARCH=x86-64-universal GIT_SHA={SF.get('sf.gitSha', '')} GIT_DATE={SF.get('sf.gitDate', '')}"
        " > /tmp/build.log 2>&1 || (tail -40 /tmp/build.log; exit 1)",
        # Stockfish finds its network beside itself. A build that cannot search must not be deployed.
        f"mkdir /stockfish && mv /sf/src/stockfish /sf/src/{SF_NET} /stockfish/ && rm -rf /sf"
        " && /stockfish/stockfish bench > /tmp/bench.log 2>&1; grep 'Nodes searched' /tmp/bench.log && grep 'Nodes/second' /tmp/bench.log",
    )
    .pip_install("aiohttp==3.13.2")
    # Where finished searches are kept: another Stockfish or network gets a new, empty place.
    .env({"CACHE_NAME": f"luna-searches-{SF_COMMIT[:12]}-{SF_NET.removesuffix('.nnue')}"})
    .add_local_file(HERE / "engine_server.py", "/app/engine_server.py")
)

CORES = 8
# Answers of Luna's that players reported (engine_server.py): `modal volume ls luna-reports`.
REPORTS = "luna-reports"


@app.server(
    name="engine",
    image=stockfish_image,
    cpu=CORES,
    memory=4096,
    port=8000,
    routing_region="ap-south",
    # A review uses every core. More testers at once get another container, up to a limit that protects the credits.
    target_concurrency=2,
    max_containers=3,
    scaledown_window=120,
    exit_grace_period=900,  # a review in progress may finish
    volumes={"/reports": modal.Volume.from_name(REPORTS, create_if_missing=True)},
)
class Engine:
    @modal.enter()
    def start(self):
        self.server = subprocess.Popen(["python", "/app/engine_server.py"], env={
            **os.environ,  # Modal's own variables, which the saved searches need
            "PORT": "8000", "STOCKFISH": "/stockfish/stockfish", "WORKERS": str(CORES),
            "REPORTS": "/reports", "REPORTS_VOLUME": REPORTS,
        })

    @modal.exit()
    def stop(self):
        self.server.terminate()


# The same file the phone downloaded (android/llm/.../LunaModel.kt), by revision and checksum.
MODEL_URL = "https://huggingface.co/D-Leap07/Luna/resolve/12ff2cdd9026badcdbebfedafb9ee09b6679d918/luna-gemma4-insights-E4B-Q4_K_M.gguf"
MODEL_SHA256 = "5af9a50fb254ce277ce6d5ae73d33b813ddbed0ab9a6f2b10a1aa267db65081f"
MODEL = "/models/luna.gguf"
CHATS = 4
CHUNK = 16 << 20

luna_image = (
    modal.Image.from_registry(
        "ghcr.io/ggml-org/llama.cpp:server-cuda-b13810",
        setup_dockerfile_commands=["RUN apt-get update && apt-get install -y python3 python3-pip python3-venv curl && ln -sf /usr/bin/python3 /usr/local/bin/python", "ENTRYPOINT []"],
    )
    .run_commands(f"mkdir -p /models && curl -fsSL -o {MODEL} {MODEL_URL} && echo '{MODEL_SHA256}  {MODEL}' | sha256sum -c")
)


@app.server(
    name="luna",
    image=luna_image,
    # A T4 is cheaper by the hour, but often takes minutes to get; these start in seconds.
    gpu=["L4", "A10"],
    cpu=2,
    memory=8192,
    port=8080,
    startup_timeout=300,
    routing_region="ap-south",
    target_concurrency=CHATS,
    max_containers=2,
    # Long enough to read an answer and ask the next question.
    scaledown_window=180,
    exit_grace_period=120,
)
class Luna:
    @modal.enter()
    def start(self):
        # llama.cpp alone would read the 5 GB in small pieces, which takes minutes from Modal's network disk.
        # Many readers at once bring the file into memory in a few seconds.
        def read(offset: int):
            with open(MODEL, "rb", buffering=0) as f:
                f.seek(offset)
                f.read(CHUNK)

        with ThreadPoolExecutor(32) as pool:
            list(pool.map(read, range(0, os.path.getsize(MODEL), CHUNK)))
        # The same settings as the phone's LlamaServer.kt, with room for several players at once.
        self.server = subprocess.Popen([
            "/app/llama-server", "--model", MODEL, "--host", "0.0.0.0", "--port", "8080",
            "--n-gpu-layers", "999", "--ctx-size", str(8192 * CHATS), "--parallel", str(CHATS),
            "--jinja", "--reasoning-budget", "0", "--offline", "--no-slots", "--no-webui",
        ])

    @modal.exit()
    def stop(self):
        self.server.terminate()
