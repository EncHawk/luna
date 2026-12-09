import type { ReviewPly } from "../../shared/types";
export function graphPoints(plies: ReviewPly[], total: number) {
  return plies.map(p => ({ ply: p.ply, x: p.ply / Math.max(1, total) * 600, y: 120 - (p.color === "w" ? p.winAfter : 100 - p.winAfter) * 1.2 }));
}
export function EvalGraph({ plies, total, selectedPly, onSelect }: { plies: ReviewPly[]; total: number; selectedPly: number; onSelect(ply: number): void }) {
  const points = graphPoints(plies, total);
  return <section className="panel" aria-label="Evaluation graph"><h2>Evaluation for White</h2><p className="muted">White’s winning chances, 0–100%. Select a point to jump.</p>
    <svg className="eval-graph" viewBox="-25 -12 650 150" role="group" aria-label="Winning chances by ply">
      <text x="-24" y="5">100</text><text x="-20" y="64">50</text><text x="-12" y="120">0</text>
      <path d="M0 60 H600" className="graph-midline" />
      <polyline points={points.map(p => `${p.x},${p.y}`).join(" ")} className="graph-line" />
      {points.map(p => <circle key={p.ply} cx={p.x} cy={p.y} r={selectedPly === p.ply ? 5 : 3} tabIndex={0} role="button" aria-label={`Ply ${p.ply}, White ${Math.round(100 - p.y / 1.2)} percent`} aria-pressed={selectedPly === p.ply} onClick={() => onSelect(p.ply)} onKeyDown={e => { if (e.key === "Enter" || e.key === " ") { e.preventDefault(); onSelect(p.ply); } }} />)}
    </svg></section>;
}
