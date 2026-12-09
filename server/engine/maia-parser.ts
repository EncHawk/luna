// lc0 v0.31.2 src/mcts/search.cc PrintRootStats: P is a percentage, not visits or Q.
export function parsePolicyLine(line: string): { uci: string; prob: number } | null {
  const match = /^info string\s+([a-h][1-8][a-h][1-8][qrbn]?)\s+\(\s*\d+\s*\)\s+N:\s*\d+\s+\(\+\s*\d+\)\s+\(P:\s*(\d+(?:\.\d+)?)%\)(?:\s|$)/.exec(line);
  if (!match) return null;
  const prob = Number(match[2]);
  return Number.isFinite(prob) && prob <= 100 ? { uci: match[1]!, prob } : null;
}
