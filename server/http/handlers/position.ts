import { positionRequestSchema, fenImportRequestSchema } from "../../../shared/schemas";
import type { HistoryEntry } from "../../../shared/types";
import { AppError } from "../../../shared/errors";
import { Position, parseLooseFen } from "../../chess/position";
import { readJson } from "../middleware";

export async function position(req: Request): Promise<Response> {
  const { fen, moves } = await readJson(req, positionRequestSchema);
  let current = Position.fromStrictFen(fen);
  const history: HistoryEntry[] = [];
  for (const [index, uci] of (moves ?? []).entries()) {
    const move = current.legalMoves().find(move => move.uci === uci);
    if (!move) throw new AppError("illegal_move", `Move ${uci} is not legal at ply ${index + 1}`, { move: uci, ply: index + 1 });
    current = current.play(uci);
    history.push({ uci, san: move.san, fen: current.fen() });
  }
  const view = current.view();
  if (moves) {
    view.history = history;
    const last = history.at(-1);
    if (last) view.lastMove = { uci: last.uci, san: last.san };
  }
  return Response.json(view);
}

export async function importFen(req: Request): Promise<Response> {
  const { input } = await readJson(req, fenImportRequestSchema);
  const { position, warnings } = parseLooseFen(input);
  return Response.json({ ...position.view(), warnings });
}
