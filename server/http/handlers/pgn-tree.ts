import { existsSync } from "node:fs";
import { dirname, resolve } from "node:path";
import { openingRequestSchema, pgnTreeRequestSchema } from "../../../shared/schemas";
import { parsePgnTree } from "../../chess/pgn-tree";
import { deepestOpening, openingTable } from "../../chess/openings";
import { readJson } from "../middleware";

/** POST /api/pgn/tree: a PGN (first game) as an analysis tree with side lines, comments and NAGs. */
export async function pgnTree(req: Request): Promise<Response> {
  const { pgn } = await readJson(req, pgnTreeRequestSchema);
  return Response.json(parsePgnTree(pgn));
}
/** The optional opening table lives beside the database as openings.tsv; it is never downloaded. */
export const openingsPath = (dbPath: string) => {
  const override = resolve(dirname(dbPath), "openings.tsv");
  return existsSync(override) ? override : new URL("../../../../vendor/chess-openings/openings.tsv", import.meta.url).pathname;
};
/** POST /api/opening: the deepest named opening along a line of FENs, or null (available:false without the file). */
export async function opening(req: Request, dbPath: string): Promise<Response> {
  const { fens } = await readJson(req, openingRequestSchema);
  const table = openingTable(openingsPath(dbPath));
  return Response.json({ opening: table ? deepestOpening(table, fens) : null, available: !!table });
}
