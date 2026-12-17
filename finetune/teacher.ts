import type { ChatMessage } from "../server/narrator/client";
export interface Teacher { url: string; model: string; ollama: boolean }
export async function teacherDraft(teacher: Teacher, messages: ChatMessage[], signal: AbortSignal, jsonSchema?: Record<string, unknown>) {
  const origin = new URL(teacher.url);
  if (!["http:", "https:"].includes(origin.protocol) || origin.username || origin.password || origin.pathname !== "/" || origin.search || origin.hash) throw new Error("Teacher URL must be an HTTP(S) origin");
  const body = teacher.ollama
    ? { model: teacher.model, messages, stream: false, think: false, ...(jsonSchema ? { format: jsonSchema } : {}), options: { num_predict: 256, temperature: .3, num_ctx: 8192 } }
    : { model: teacher.model, messages, stream: false, ...(jsonSchema ? { response_format: { type: "json_schema", json_schema: { name: "fact_selection", strict: true, schema: jsonSchema } } } : {}), max_tokens: 256, temperature: .3, reasoning_effort: "none" };
  const response = await fetch(new URL(teacher.ollama ? "/api/chat" : "/v1/chat/completions", origin), {
    method: "POST", headers: { "Content-Type": "application/json", ...(process.env.TEACHER_API_KEY ? { Authorization: `Bearer ${process.env.TEACHER_API_KEY}` } : {}) },
    body: JSON.stringify(body), signal: AbortSignal.any([signal, AbortSignal.timeout(45000)]), redirect: "error",
  });
  if (!response.ok) throw new Error(`Teacher HTTP ${response.status}`);
  const data = await response.json(), message = teacher.ollama ? data.message : data.choices?.[0]?.message;
  if (message?.thinking || message?.reasoning || message?.reasoning_content) throw new Error("Teacher returned reasoning; thinking-off was not honoured");
  if (typeof message?.content !== "string" || message.content.length > 64000) throw new Error("Teacher returned no content");
  return message.content as string;
}
