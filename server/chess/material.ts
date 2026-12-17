import type { Position } from "./position";
export function materialAlongPv(position: Position, pv: readonly string[]): number[] {
  const balances: number[] = [];
  for (const move of pv) { position = position.play(move); balances.push(position.material().balance); }
  return balances;
}
