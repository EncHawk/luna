import type { AnalysisProgress, AnalysisResult, MoveRef } from "./types";

export interface OpeningLine { id: string; eco: string; name: string; uci: string[]; sans: string[] }
export interface OpeningNode { uci: string; san: string; lines: OpeningLine[]; children: Map<string, OpeningNode> }
export function openingTree(lines: readonly OpeningLine[]): OpeningNode {
  const root: OpeningNode = { uci: "", san: "", lines: [], children: new Map() };
  for (const line of lines) {
    let node = root; node.lines.push(line);
    line.uci.forEach((uci, index) => {
      let child = node.children.get(uci);
      if (!child) { child = { uci, san: line.sans[index]!, lines: [], children: new Map() }; node.children.set(uci, child); }
      node = child; node.lines.push(line);
    });
  }
  return root;
}
export function searchOpenings(lines: readonly OpeningLine[], query: string): OpeningLine[] {
  const words = query.trim().toLocaleLowerCase().split(/\s+/).filter(Boolean);
  return lines.filter(line => words.every(word => `${line.eco} ${line.name}`.toLocaleLowerCase().includes(word)));
}
export interface PrepOptions { depth: number; multipv: number; movetime?: number }
export interface PrepNarration { text: string; moveRefs: MoveRef[] }
export interface PrepSection extends PrepNarration { title: string; evaluation: string }
export interface PrepResult { analysis: AnalysisResult; sections: PrepSection[]; comparison: { book: PrepNarration; best: PrepNarration; difference: string | null } | null }
export type PrepEvent = { ply: number } & ({ kind: "analysis"; analysis: AnalysisResult } | { kind: "progress"; progress: AnalysisProgress } | { kind: "result"; result: PrepResult } | { kind: "working"; stage: string });
