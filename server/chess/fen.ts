import { Chess } from "chessops/chess";
import { parseFen, makeFen } from "chessops/fen";
import { AppError } from "../../shared/errors";

// Only the engine input guard is needed in M0; permissive FEN import is M1.
export function canonicalEngineFen(text: string): string {
  if (/[\r\n\0]/.test(text)) throw new AppError("invalid_fen", "FEN must be a single line");
  const setup = parseFen(text);
  if (setup.isErr) throw new AppError("invalid_fen", "Cannot parse FEN");
  const position = Chess.fromSetup(setup.value);
  if (position.isErr) throw new AppError("invalid_fen", "Illegal chess position");
  return makeFen(position.value.toSetup());
}
