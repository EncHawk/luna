import { z } from "zod";

export const healthSchema = z.object({
  ok: z.boolean(),
  engine: z.object({
    name: z.string().nullable(), version: z.string().nullable(),
    poolSize: z.number().int().nonnegative(), busy: z.number().int().nonnegative(),
    state: z.enum(["starting", "idle", "searching", "stopping", "dead"]),
    error: z.string().optional(),
  }),
  narrator: z.object({
    mode: z.enum(["model", "hybrid", "template"]), modelFile: z.string(),
    state: z.literal("not_implemented"),
  }),
  maia: z.object({ available: z.boolean(), ratings: z.array(z.number().int()) }),
  db: z.object({ ok: z.boolean() }),
});
