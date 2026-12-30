import type { BestMoveRecord, InfoRecord, UciMove } from "../../shared/types";

export const isUciMove = (value: string): value is UciMove => /^[a-h][1-8][a-h][1-8][qrbn]?$/.test(value);

export function parseIdLine(line: string): { field: "name" | "author"; value: string } | null {
  const match = /^id (name|author) (\S[^\r\n]*)$/.exec(line.trim());
  return match ? { field: match[1] as "name" | "author", value: match[2]! } : null;
}

export function parseBestMoveLine(line: string): BestMoveRecord | null {
  const parts = line.trim().split(/\s+/);
  if (parts[0] !== "bestmove" || (parts.length !== 2 && parts.length !== 4)) return null;
  const move = parts[1]!;
  if (!isUciMove(move) && move !== "(none)" && move !== "0000") return null;
  const result: BestMoveRecord = { bestmove: isUciMove(move) ? move : null };
  if (parts.length === 4) {
    if (parts[2] !== "ponder" || !isUciMove(parts[3]!)) return null;
    result.ponder = parts[3]!;
  }
  return result;
}

// Stockfish can add optional fields; ignore unknown tokens, validate every field we consume.
export function parseInfoLine(line: string): InfoRecord | null {
  const tokens = line.trim().split(/\s+/);
  if (tokens[0] !== "info" || tokens.includes("string") || tokens.includes("currmove")) return null;
  const record: Partial<InfoRecord> = { multipv: 1 };
  const seen = new Set<string>();
  const numeric = { depth: "depth", seldepth: "seldepth", multipv: "multipv", nodes: "nodes", nps: "nps", time: "timeMs" } as const;
  let i = 1;
  const integer = (signed = false): number | null => {
    const token = tokens[i++];
    if (token === undefined || !(signed ? /^-?\d+$/ : /^\d+$/).test(token)) return null;
    const value = Number(token);
    return Number.isSafeInteger(value) ? value : null;
  };
  while (i < tokens.length) {
    const token = tokens[i++]!;
    if (token in numeric || ["score", "wdl", "pv", "lowerbound", "upperbound"].includes(token)) {
      if (seen.has(token)) return null;
      seen.add(token);
    }
    if (Object.hasOwn(numeric, token)) {
      const value = integer();
      if (value === null || (token === "multipv" && value < 1)) return null;
      record[numeric[token as keyof typeof numeric]] = value;
    } else if (token === "score") {
      const kind = tokens[i++];
      const value = integer(true);
      if (value === null || (kind !== "cp" && kind !== "mate")) return null;
      record.score = kind === "cp" ? { cp: value } : { mate: value };
    } else if (token === "lowerbound" || token === "upperbound") {
      if (!record.score || record.bound) return null;
      record.bound = token;
    } else if (token === "wdl") {
      const w = integer(), d = integer(), l = integer();
      if (w === null || d === null || l === null || w + d + l !== 1000) return null;
      record.wdl = [w, d, l];
    } else if (token === "pv") {
      const pv = tokens.slice(i);
      if (!pv.length || !pv.every(isUciMove)) return null;
      record.pv = pv;
      break;
    }
  }
  if (record.depth === undefined || !record.score || !record.pv) return null;
  return record as InfoRecord;
}

/** "17.1" for a release, "dev-20261208" for a build from source. */
export function stockfishVersion(name: string): string | null {
  return /^Stockfish\s+(\d+(?:\.\d+)*|dev-\d{8})(?=[\s-]|$)/i.exec(name)?.[1] ?? null;
}
/** Stockfish 16, which the app needs, was released on 2023-06-29. */
export function supportedStockfish(version: string | null): boolean {
  if (!version) return false;
  return version.startsWith("dev-") ? Number(version.slice(4)) >= 20230629 : Number(version.split(".")[0]) >= 16;
}
