import { z } from "zod";
import { downloadStatusSchema, hubRepoSchema, installedModelSchema } from "../../shared/model-library";
import { ApiFailure } from "./client";
import { readSse } from "./stream";
const catalogSchema = z.object({ name: z.string(), file: z.string(), sizeBytes: z.number(), license: z.string(), minLlamaCpp: z.string(), quantization: z.string(), url: z.string() });
export const modelOverviewSchema = z.object({ directory: z.string(), installed: z.array(installedModelSchema), catalog: z.array(catalogSchema), download: downloadStatusSchema, ollama: z.object({ available: z.boolean(), model: z.string(), digest: z.string().nullable() }).optional() });
export type ModelOverview = z.infer<typeof modelOverviewSchema>;
export async function modelRequest<T>(path: string, schema: z.ZodType<T>, body?: unknown, signal?: AbortSignal): Promise<T> {
  const response = await fetch(`/api/models${path}`, { headers: { "X-Model-Manager": "1", ...(body === undefined ? {} : { "Content-Type": "application/json" }) }, ...(body === undefined ? {} : { method: "POST", body: JSON.stringify(body) }), ...(signal ? { signal } : {}) });
  const data = await response.json(); if (!response.ok) throw new ApiFailure(data.error?.code ?? "bad_response", data.error?.message ?? "Model operation failed"); return schema.parse(data);
}
export const modelsApi = {
  overview: (signal?: AbortSignal) => modelRequest("", modelOverviewSchema, undefined, signal),
  hub: (repo: string, signal?: AbortSignal) => modelRequest("/hf", hubRepoSchema, { repo }, signal),
  action: (path: string, body: unknown, signal?: AbortSignal) => modelRequest(path, z.unknown(), body, signal),
  run: (signal?: AbortSignal) => modelRequest("/run", z.object({ state: z.string(), error: z.string().nullable() }), {}, signal),
  async *progress(signal: AbortSignal) {
    const response = await fetch("/api/models/download/events", { headers: { "X-Model-Manager": "1" }, signal });
    if (!response.ok) throw new Error("Download progress connection failed");
    for await (const event of readSse(response)) if (event.event === "progress") yield downloadStatusSchema.parse(JSON.parse(event.data));
  },
};
