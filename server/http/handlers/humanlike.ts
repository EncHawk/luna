import { AppError } from "../../../shared/errors";
import { humanLikeRequestSchema, humanLikeSchema } from "../../../shared/schemas";
import type { Maia } from "../../engine/maia";

export async function humanlike(req: Request, maia?: Maia, defaultRating = 1500) {
  const query = Object.fromEntries(new URL(req.url).searchParams);
  const parsed = humanLikeRequestSchema.safeParse({ ...query, rating: query.rating === undefined ? defaultRating : Number(query.rating) });
  if (!parsed.success) throw new AppError("bad_request", "Invalid human comparison query", { fields: parsed.error.flatten() });
  if (!maia) throw new AppError("engine_unavailable", "Maia is not configured; set LC0_PATH and MAIA_WEIGHTS_DIR");
  return Response.json(humanLikeSchema.parse(await maia.humanMoves(parsed.data.fen, parsed.data.rating, req.signal)));
}
