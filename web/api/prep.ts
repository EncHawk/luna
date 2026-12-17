import { ApiFailure } from "./client";
export async function prepRequest<T>(path: string, body?: unknown, method = body === undefined ? "GET" : "POST", signal?: AbortSignal): Promise<T> {
  const response = await fetch(`/api/prep/${path}`, { method, ...(signal ? { signal } : {}), ...(body === undefined ? {} : { headers: { "Content-Type": "application/json" }, body: JSON.stringify(body) }) });
  const data = await response.json();
  if (!response.ok) throw new ApiFailure(data.error?.code ?? "bad_response", data.error?.message ?? "Prep request failed", data.error?.details ?? {});
  return data as T;
}
