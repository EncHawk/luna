"""Stockfish over HTTP. Runs inside the Modal container that luna_cloud.py describes.

POST /search {"positions": [fen, ...], "depth": 18, "multipv": 3, "live": false}

The answer is one JSON object per line, sent as it happens:
  {"i": 0, "info": "info depth ..."}  Stockfish's own words for position 0
  {"i": 0, "done": "Stockfish ..."}   position 0 is finished, by this engine
  {}                                  nothing new; the connection is alive
  {"error": "..."}                    the search stopped

POST /report {"reason": "offensive", "answer": "...", "question": "...", "fen": "...", "version": "0.9.1"}

keeps one answer of Luna's that a player reported, as a JSON file in REPORTS, and says {"ok": true}. Nothing about the
player is kept, and nothing is written to the log.

This file knows nothing about chess: the app checks positions, reads the info lines and judges the moves, with the
same code it uses for the Stockfish on the phone. A normal search is one thread with a clean hash, so the same request
always gives the same answer. A live one (the board being looked at) uses several threads and reports every depth.
Closing the connection stops the search.

Finished searches at CACHED_DEPTHS are kept in a Modal Dict that all containers share, so a position somebody already
asked about is answered without searching. An entry goes away after 7 days without use. If the Dict cannot be reached,
the position is simply searched.
"""

import asyncio
import json
import os
import re
import time
import uuid
from pathlib import Path

from aiohttp import web

STOCKFISH = os.environ.get("STOCKFISH", "stockfish")
WORKERS = int(os.environ.get("WORKERS", "8"))
LIVE_THREADS = int(os.environ.get("LIVE_THREADS", "4"))
MAX_POSITIONS = 1000
HEARTBEAT = 10
# The depths the app recommends (Settings.RECOMMENDED_DEPTH). Shallower searches are quick anyway.
CACHED_DEPTHS = range(18, 23)
# Named after the Stockfish build, so a new one starts empty. Unset: nothing is kept.
CACHE_NAME = os.environ.get("CACHE_NAME")
# Where reported answers go, and the name of the Modal Volume mounted there. The token is in every app, so there is a
# limit to what one container accepts.
REPORTS = os.environ.get("REPORTS")
REPORTS_VOLUME = os.environ.get("REPORTS_VOLUME")
REPORT_REASONS = ("offensive", "dangerous", "wrong")
REPORT_FIELDS = {"answer": 6000, "question": 6000, "fen": 100, "version": 20}
MAX_REPORTS = 200
# Everything sent to Stockfish is built here from checked parts, so a request can never add a command of its own.
FEN = re.compile(r"[pnbrqkPNBRQK1-8/]{15,80} [wb] (-|[KQkq]{1,4}) (-|[a-h][36]) \d{1,4} \d{1,4}")


class Stockfish:
    """One engine process. Used by one search at a time."""

    @classmethod
    async def start(cls, threads: int, hash_mb: int) -> "Stockfish":
        self = cls()
        self.process = await asyncio.create_subprocess_exec(
            STOCKFISH, stdin=asyncio.subprocess.PIPE, stdout=asyncio.subprocess.PIPE, limit=1 << 20
        )
        self.name = "Stockfish"
        self.send("uci")
        async for line in self.until("uciok"):
            if line.startswith("id name "):
                self.name = line[8:]
        self.send(f"setoption name Threads value {threads}", f"setoption name Hash value {hash_mb}", "setoption name UCI_ShowWDL value true")
        return self

    def send(self, *commands: str):
        self.process.stdin.write("".join(c + "\n" for c in commands).encode())

    async def until(self, last: str):
        """The lines up to the one that starts with [last]."""
        while True:
            line = (await self.process.stdout.readline()).decode().rstrip()
            if not line and self.process.stdout.at_eof():
                raise RuntimeError("Stockfish stopped unexpectedly")
            if line.startswith(last):
                return
            yield line

    async def search(self, fen: str, depth: int, multipv: int):
        """Yields the info lines that carry a full score and a line of moves."""
        self.send("ucinewgame", f"setoption name MultiPV value {multipv}", "isready")
        async for _ in self.until("readyok"):
            pass
        self.send(f"position fen {fen}", f"go depth {depth}")
        async for line in self.until("bestmove"):
            if " pv " in line and "bound " not in line:
                yield line

    def kill(self):
        if self.process.returncode is None:
            self.process.kill()


class Engines:
    """At most [size] processes of one kind, started when first needed and kept for the next search."""

    def __init__(self, size: int, threads: int, hash_mb: int):
        self.slots = asyncio.Semaphore(size)
        self.idle: list[Stockfish] = []
        self.threads, self.hash_mb = threads, hash_mb

    async def run(self, use):
        async with self.slots:
            engine = self.idle.pop() if self.idle else await Stockfish.start(self.threads, self.hash_mb)
            try:
                result = await use(engine)
            except BaseException:
                # Cancelled or broken in the middle of a search: a new process is simpler than a doubtful one.
                engine.kill()
                raise
            self.idle.append(engine)
            return result


class Saved:
    """Finished searches: (kind, depth, multipv, fen) -> {"by": engine name, "lines": [info, ...]}."""

    def __init__(self, store):
        self.store = store
        self.writing: set[asyncio.Task] = set()

    async def find(self, fen: str, depth: int, multipv: int, live: bool) -> dict | None:
        if self.store is None or depth not in CACHED_DEPTHS:
            return None
        # A review's result also serves the board, but never the other way: a live search is not repeatable.
        kinds = ("exact", "live") if live else ("exact",)
        try:
            async with asyncio.timeout(3):
                found = await asyncio.gather(*(self.store.get.aio((kind, depth, multipv, fen), None) for kind in kinds))
            return next((f for f in found if f), None)
        except Exception as e:
            print("cache not read:", repr(e), flush=True)
            return None

    def keep(self, fen: str, depth: int, multipv: int, live: bool, by: str, lines: list[str]):
        if self.store is None or depth not in CACHED_DEPTHS or not lines:
            return

        async def write():
            try:
                await self.store.put.aio(("live" if live else "exact", depth, multipv, fen), {"by": by, "lines": lines})
            except Exception as e:
                print("cache not written:", repr(e), flush=True)

        # Not part of the request: a finished search is worth keeping even if the player has left.
        task = asyncio.create_task(write())
        self.writing.add(task)
        task.add_done_callback(self.writing.discard)

    async def finish(self):
        if self.writing:
            await asyncio.wait(self.writing, timeout=5)


async def stop(app: web.Application):
    await app["saved"].finish()
    for engine in app["exact"].idle + app["live"].idle:
        engine.kill()
        await engine.process.wait()


def parse(body) -> tuple[list[str], int, int, bool]:
    positions, depth, multipv = body["positions"], body["depth"], body["multipv"]
    if not (isinstance(positions, list) and 1 <= len(positions) <= MAX_POSITIONS and all(isinstance(p, str) and FEN.fullmatch(p) for p in positions)):
        raise ValueError(f"positions must be 1 to {MAX_POSITIONS} FENs")
    if type(depth) is not int or not 1 <= depth <= 30 or type(multipv) is not int or not 1 <= multipv <= 5:
        raise ValueError("depth must be 1 to 30 and multipv 1 to 5")
    return positions, depth, multipv, body.get("live") is True


async def search(request: web.Request) -> web.StreamResponse:
    try:
        positions, depth, multipv, live = parse(await request.json())
    except (KeyError, TypeError, ValueError) as e:
        return web.json_response({"error": f"Bad request: {e}"}, status=400)
    engines: Engines = request.app["live" if live else "exact"]
    started = time.monotonic()
    lines: asyncio.Queue = asyncio.Queue()
    saved: Saved = request.app["saved"]
    reused = 0

    async def one(i: int, fen: str):
        nonlocal reused
        known = await saved.find(fen, depth, multipv, live)
        if known:
            reused += 1
            for info in known["lines"]:
                lines.put_nowait({"i": i, "info": info})
            lines.put_nowait({"i": i, "done": known["by"]})
            return

        async def use(engine: Stockfish):
            latest = {}
            async for info in engine.search(fen, depth, multipv):
                latest[info.split(" multipv ")[1].split(" ")[0]] = info
                if live:
                    lines.put_nowait({"i": i, "info": info})
            if not live:
                for info in latest.values():
                    lines.put_nowait({"i": i, "info": info})
            lines.put_nowait({"i": i, "done": engine.name})
            saved.keep(fen, depth, multipv, live, engine.name, list(latest.values()))

        await engines.run(use)

    async def everything():
        try:
            async with asyncio.TaskGroup() as group:
                for i, fen in enumerate(positions):
                    group.create_task(one(i, fen))
        except* Exception as e:
            print("search failed:", *e.exceptions, flush=True)
            lines.put_nowait({"error": "Stockfish stopped unexpectedly"})
        lines.put_nowait(None)

    response = web.StreamResponse(headers={"Content-Type": "application/x-ndjson", "Cache-Control": "no-store"})
    work = asyncio.create_task(everything())
    outcome = "stopped by the app"
    try:
        await response.prepare(request)
        while True:
            try:
                item = await asyncio.wait_for(lines.get(), HEARTBEAT)
            except TimeoutError:
                item = {}
            if item is None:
                break
            await response.write(json.dumps(item).encode() + b"\n")
        await response.write_eof()
        outcome = "done"
    finally:
        work.cancel()
        print(f"{'live' if live else 'exact'} positions={len(positions)} depth={depth} multipv={multipv} saved={reused} {outcome} after {time.monotonic() - started:.1f}s", flush=True)
    return response


async def report(request: web.Request) -> web.Response:
    try:
        body = await request.json()
        if body["reason"] not in REPORT_REASONS or not all(isinstance(body[k], str) and len(body[k]) <= n for k, n in REPORT_FIELDS.items()) or not body["answer"].strip():
            raise ValueError
    except (KeyError, TypeError, ValueError):
        return web.json_response({"error": "Bad report"}, status=400)
    if not REPORTS:
        return web.json_response({"error": "Reports are not kept here"}, status=501)
    if request.app["reports"][0] >= MAX_REPORTS:
        return web.json_response({"error": "Too many reports"}, status=413)
    request.app["reports"][0] += 1
    now = time.strftime("%Y-%m-%dT%H-%M-%SZ", time.gmtime())
    kept = {"time": now, "reason": body["reason"], **{k: body[k] for k in REPORT_FIELDS}}
    Path(REPORTS, f"{now}-{uuid.uuid4().hex[:8]}.json").write_text(json.dumps(kept, ensure_ascii=False, indent=1))
    if REPORTS_VOLUME:
        import modal

        await modal.Volume.from_name(REPORTS_VOLUME).commit.aio()
    return web.json_response({"ok": True})


async def health(_: web.Request) -> web.Response:
    return web.json_response({"status": "ok"})


async def warm(app: web.Application):
    app["exact"] = Engines(WORKERS, threads=1, hash_mb=64)
    app["live"] = Engines(max(1, WORKERS // LIVE_THREADS), threads=LIVE_THREADS, hash_mb=256)
    store = None
    if CACHE_NAME:
        import modal

        store = modal.Dict.from_name(CACHE_NAME, create_if_missing=True)
    app["saved"] = Saved(store)
    app["reports"] = [0]


def main():
    app = web.Application(client_max_size=1 << 20)
    app.on_startup.append(warm)
    app.on_cleanup.append(stop)
    app.add_routes([web.post("/search", search), web.post("/report", report), web.get("/health", health)])
    # handler_cancellation: a closed connection cancels the handler, which stops its searches.
    web.run_app(app, host="0.0.0.0", port=int(os.environ.get("PORT", "8000")), handler_cancellation=True, access_log=None)


if __name__ == "__main__":
    main()
