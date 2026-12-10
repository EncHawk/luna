import { z } from "zod";
export const installedModelSchema = z.object({
  file: z.string(), name: z.string(), path: z.string(), sizeBytes: z.number(), quantization: z.string(), architecture: z.string(), contextLength: z.number().nullable(),
  source: z.string(), license: z.string(), minLlamaCpp: z.string().nullable(), hashStatus: z.enum(["verified", "unverified source", "not checked", "changed"]), sha256: z.string().nullable(),
  active: z.boolean(), reference: z.boolean(), error: z.string().nullable(),
});
export const hubFileSchema = z.object({ file: z.string(), path: z.string(), sizeBytes: z.number().int().positive(), sha256: z.string().nullable() });
export const hubRepoSchema = z.object({ repo: z.string(), revision: z.string(), license: z.string(), url: z.string(), files: z.array(hubFileSchema) });
export const downloadStatusSchema = z.object({
  state: z.enum(["idle", "downloading", "verifying", "paused", "failed", "complete", "cancelled"]), file: z.string().nullable(), bytes: z.number(), total: z.number(), speed: z.number(), eta: z.number().nullable(), error: z.string().nullable(),
});
export type InstalledModel = z.infer<typeof installedModelSchema>;
export type HubRepo = z.infer<typeof hubRepoSchema>;
export type DownloadStatus = z.infer<typeof downloadStatusSchema>;
export const modelInstallSchema = z.discriminatedUnion("source", [
  z.object({ source: z.literal("catalog"), file: z.string(), acceptLicense: z.literal(true) }).strict(),
  z.object({ source: z.literal("hf"), repo: z.string().max(300), revision: z.string().regex(/^[a-f0-9]{40}$/), path: z.string().max(500), acceptLicense: z.literal(true) }).strict(),
]);
export const modelImportSchema = z.object({ path: z.string().min(1).max(4096), mode: z.enum(["reference", "copy"]) }).strict();
export const modelFileSchema = z.object({ file: z.string().min(1).max(230) }).strict();
