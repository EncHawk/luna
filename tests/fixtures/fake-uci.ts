import type { Position } from "../../server/chess/position";
import { existsSync, writeFileSync, appendFileSync } from "node:fs";
import { safeOutput } from "./safe-output";

// A deliberately scripted test engine; proves application behavior, never real engine strength or performance.
const [mode = "normal", log, marker] = process.argv.slice(2);
const logPath = safeOutput(log), markerPath = safeOutput(marker);
const EvidencePosition = mode.startsWith("evidence") ? (await import("../../server/chess/position")).Position : undefined;
let currentFen = "";
let searches = 0, readyCount = 0, multipv = 3, black = false;
const timers: ReturnType<typeof setTimeout>[] = [];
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
  } else if (line.startsWith("setoption name MultiPV value ")) {
    multipv = Number(line.split(" ").at(-1));
  } else if (line.startsWith("position fen ")) {
    black = line.split(" ")[3] === "b";
    currentFen = line.slice("position fen ".length);
  } else if (line.startsWith("go ") && mode.startsWith("evidence")) {
    const position = EvidencePosition!.fromStrictFen(currentFen);
    // Scripted constant scores; chess core supplies legal PVs for arbitrary fact fixtures.
    const ordered = (p: Position) => p.legalMoves().sort((a, b) => Number(b.flags.includes("mate")) - Number(a.flags.includes("mate")) || Number(b.flags.includes("capture")) - Number(a.flags.includes("capture")) || a.uci.localeCompare(b.uci));
    const moves = ordered(position).slice(0, multipv);
    const depth = line.includes("depth") ? Number(/\bdepth (\d+)/.exec(line)?.[1] ?? "8") : 8;
    for (const [i, move] of moves.entries()) {
      let p = position.play(move.uci); const pv = [move.uci];
      for (let ply = 1; ply < 3; ply++) { const next = ordered(p)[0]; if (!next) break; pv.push(next.uci); p = p.play(next.uci); }
      const wdl = mode === "evidence-socratic" ? ["400 500 100", "380 500 120", "379 500 121", "350 500 150", "300 500 200"][i]! : "400 500 100";
      output(`info depth ${depth} multipv ${i + 1} score cp ${30 - i * 10} wdl ${wdl} pv ${pv.join(" ")}`);
    }
    if (mode !== "evidence-hang") pending = setTimeout(() => output(`bestmove ${moves[0]?.uci ?? "(none)"}`), 5);
  } else if (line.startsWith("go ") && mode.startsWith("analysis")) {
    const lines = black ? ["e7e5 g1f3 b8c6", "c7c5 g1f3 d7d6", "e7e6 d2d4 d7d5", "d7d5 e4d5 d8d5", "g8f6 e4e5 f6d5"]
      : ["e2e4 e7e5 g1f3", "d2d4 d7d5 c2c4", "g1f3 d7d5 d2d4", "c2c4 e7e5 b1c3", "b1c3 d7d5 d2d4"];
    const target = line.includes("depth") ? Number(/\bdepth (\d+)/.exec(line)?.[1] ?? "8") : 8;
    const depths = target < 6 ? [target] : Array.from({ length: target - 5 }, (_, i) => i + 6);
    for (const [index, depth] of depths.entries()) timers.push(setTimeout(() => {
      for (let rank = 1; rank <= multipv; rank++) {
        const pv = mode === "analysis-illegal" ? "e2e5" : lines[rank - 1];
        const score = mode === "analysis-mate" ? "mate -3" : `cp ${40 - rank * 10}`;
        output(`info depth ${depth} multipv ${rank} score ${score} wdl 400 500 100 nodes ${depth * 100} nps 12345 time ${index * 110} pv ${pv}`);
      }
      if (mode === "analysis-bounds") output(`info depth ${depth + 1} multipv 1 score cp 999 lowerbound pv ${lines[0]}`);
    }, index * (mode === "analysis-demo" ? 110 : 2)));
    if (mode !== "analysis-hang") timers.push(setTimeout(() => output(`bestmove ${black ? "e7e5" : "e2e4"}`), depths.length * (mode === "analysis-demo" ? 110 : 2) + 5));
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
    for (const timer of timers.splice(0)) clearTimeout(timer);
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
