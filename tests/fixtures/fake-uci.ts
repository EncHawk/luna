import { existsSync, writeFileSync, appendFileSync } from "node:fs";

// A deliberately scripted test engine; never used as a doctor/acceptance substitute.
const [mode = "normal", logPath, markerPath] = process.argv.slice(2);
let searches = 0, readyCount = 0;
let pending: ReturnType<typeof setTimeout> | undefined;
const output = (line: string) => process.stdout.write(`${line}\r\n`);
function command(line: string) {
  if (logPath) appendFileSync(logPath, `${line}\n`);
  if (line === "uci") {
    if (mode === "handshakehang" || (mode === "restart-fail" && markerPath && existsSync(markerPath))) return;
    if (mode === "exit-start") process.exit(3);
    process.stdout.write("id na");
    setTimeout(() => {
      output("me Fake Stockfish 17.1");
      output("id author test fixture");
      for (const name of ["Threads", "Hash", "UCI_ShowWDL", "MultiPV"]) output(`option name ${name} type spin default 1 min 1 max 128`);
      output("uciok");
    }, 2);
  } else if (line === "isready") {
    readyCount++;
    if (mode !== "readyhang" && !(mode === "freshhang" && readyCount > 1)) setTimeout(() => output("readyok"), 5);
  } else if (line.startsWith("go ")) {
    searches++;
    if (mode === "crash" || ((mode === "crash-once" || mode === "restart-fail") && markerPath && !existsSync(markerPath))) {
      if (markerPath) writeFileSync(markerPath, "crashed");
      process.exit(3);
    }
    output("info depth 4 seldepth 5 multipv 1 score cp 34 wdl 411 520 69 nodes 10 nps 100 time 1 pv e2e4 e7e5");
    if (!["waitstop", "timeout", "freshhang"].includes(mode)) {
      pending = setTimeout(() => output(`bestmove ${searches === 1 ? "e2e4" : "d2d4"} ponder e7e5`), 15);
    }
  } else if (line === "stop" && mode !== "timeout") {
    clearTimeout(pending);
    pending = setTimeout(() => output(`bestmove ${searches === 1 ? "e2e4" : "d2d4"}`), 30);
  } else if (line === "quit") process.exit(0);
}
const decoder = new TextDecoder();
let buffer = "";
for await (const chunk of Bun.stdin.stream()) {
  buffer += decoder.decode(chunk, { stream: true });
  let newline: number;
  while ((newline = buffer.indexOf("\n")) !== -1) {
    const line = buffer.slice(0, newline).trim();
    buffer = buffer.slice(newline + 1);
    command(line);
  }
}
