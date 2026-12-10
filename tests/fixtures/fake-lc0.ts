import { appendFileSync, readFileSync } from "node:fs";
import { Position } from "../../server/chess/position";
import { safeOutput } from "./safe-output";

// Protocol fixture only. Never loads a network or estimates human chess skill.
const [mode = "normal", log] = process.argv.slice(2);
const logPath = safeOutput(log);
if (logPath) appendFileSync(logPath, `argv ${JSON.stringify(process.argv.slice(4))}\n`);
let fen = "", pending: ReturnType<typeof setTimeout> | undefined;
const output = (line: string) => process.stdout.write(line + "\r\n");
function command(line: string) {
  if (logPath) appendFileSync(logPath, line + "\n");
  if (line === "uci") {
    process.stdout.write("id na");
    setTimeout(() => {
      output(`me Lc0 v${mode === "old" ? "0.25.1" : "0.31.2"} (fake fixture)`);
      output("option name WeightsFile type string default <autodiscover>");
      if (mode !== "missing-option") output("option name VerboseMoveStats type check default false");
      output("uciok");
    }, 2);
  } else if (line === "isready") { if (mode !== "readyhang") output("readyok"); }
  else if (line.startsWith("position fen ")) fen = line.slice(13);
  else if (line === "go nodes 1") {
    if (mode === "crash") process.exit(3);
    if (mode === "hang" || mode === "ignorestop") return;
    pending = setTimeout(() => {
      const moves = Position.fromStrictFen(fen).legalMoves();
      if (mode === "recorded") {
        output(readFileSync(new URL("./maia/recorded.txt", import.meta.url), "utf8").trim());
        output("bestmove c4b5"); return;
      }
      const preferred = ["e2e4", "d2d4", "g1f3", "c2c4", "b1c3"];
      const ordered = [...moves].sort((a, b) => (preferred.includes(a.uci) ? preferred.indexOf(a.uci) : 99) - (preferred.includes(b.uci) ? preferred.indexOf(b.uci) : 99) || a.uci.localeCompare(b.uci));
      const weights = ordered.map((_, i) => [40, 25, 15, 10, 5][i] ?? 5 / Math.max(1, moves.length - 5));
      const sum = weights.reduce((a, b) => a + b, 0);
      for (const [index, move] of ordered.entries()) {
        if (mode === "partial" && index > 0) break;
        let uci = move.uci;
        if (mode === "illegal") uci = "e2e5";
        if (mode === "castle" && move.flags.includes("castle")) uci = move.from + (move.to[0] === "g" ? "h" : "a") + move.to[1];
        const prob = mode === "total" ? "99.99" : (weights[index]! / sum * 100).toFixed(2);
        output(`info string ${uci}  (${index.toString().padEnd(4)}) N:       0 (+ 0) (${mode === "malformed" ? "X" : "P"}: ${prob.padStart(5)}%) (WL:  -.-----) (D: -.---) (M:  -.-) (Q: -0.12345) (U: 0.00000) (S: -0.12345) (V:  -.----)`);
      }
      output(`bestmove ${ordered[0]?.uci ?? "(none)"}`);
    }, 15);
  } else if (line === "stop" && mode !== "ignorestop") {
    clearTimeout(pending); pending = setTimeout(() => output("bestmove e2e4"), 20);
  } else if (line === "quit") process.exit(0);
}
let buffer = ""; const decoder = new TextDecoder();
for await (const bytes of Bun.stdin.stream()) {
  buffer += decoder.decode(bytes, { stream: true });
  let end: number;
  while ((end = buffer.indexOf("\n")) >= 0) { const line = buffer.slice(0, end).trim(); buffer = buffer.slice(end + 1); command(line); }
}
