export interface ChatMessage { role: "system" | "user" | "assistant"; content: string }
/** Tool calling (Ollama's /api/chat format): the model asks, the app runs the tool and answers. */
export interface ToolCall { name: string; arguments: Record<string, unknown> }
export type ToolChatMessage = ChatMessage
  | { role: "assistant"; content: string; tool_calls: { function: { name: string; arguments: Record<string, unknown> } }[] }
  | { role: "tool"; tool_name: string; content: string };
export interface ToolChat {
  chat(messages: ToolChatMessage[], options: GenerationOptions & { tools?: unknown[] }, signal: AbortSignal): Promise<{ content: string; toolCalls: ToolCall[] }>;
}
export interface GenerationOptions { maxTokens: number; temperature: number; jsonSchema?: Record<string, unknown>; onUsage?: (tokens: number) => void }
export interface ModelRuntime {
  state: string; modelHash: string; loadMs: number; peakMemoryBytes: number | null;
  error?: string | undefined;
  modelFile?: string | undefined;
  promptTokens?: number | undefined;
  ensureReady(signal: AbortSignal): Promise<void>;
  generate(messages: ChatMessage[], options: GenerationOptions, signal: AbortSignal): AsyncGenerator<string>;
  stop(): Promise<void>;
  reconfigure?(modelPath: string): Promise<void>;
}
export function assertDirectLocalRequests() {
  // Bun 1.3.3 has no reliable per-request proxy bypass; fail closed before any fetch.
  if (["HTTP_PROXY", "HTTPS_PROXY", "ALL_PROXY", "http_proxy", "https_proxy", "all_proxy"].some(name => process.env[name])) {
    throw new Error("Model transport requires proxy variables to be unset on Bun 1.3.3; using local templates instead");
  }
}
export class LocalChatClient {
  constructor(readonly baseUrl: string) {
    const url = new URL(baseUrl);
    if (url.protocol !== "http:" || url.hostname !== "127.0.0.1" || url.username || url.password || url.pathname !== "/" || url.search || url.hash) throw new Error("Narrator endpoint must be an HTTP 127.0.0.1 origin");
  }
  async *generate(messages: ChatMessage[], options: GenerationOptions, signal: AbortSignal): AsyncGenerator<string> {
    assertDirectLocalRequests();
    const response = await fetch(new URL("/v1/chat/completions", this.baseUrl), {
      method: "POST", redirect: "error", signal, headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ messages, stream: true, stream_options: { include_usage: true }, max_tokens: options.maxTokens, temperature: options.temperature, cache_prompt: true, ...(options.jsonSchema ? { response_format: { type: "json_schema", json_schema: { name: "fact_selection", strict: true, schema: options.jsonSchema } } } : {}) }),
    });
    if (!response.ok || !response.body) throw new Error(`Narrator HTTP ${response.status}`);
    const reader = response.body.getReader(), decoder = new TextDecoder();
    let buffer = "", total = 0;
    try {
      while (true) {
        const { done, value } = await reader.read();
        buffer += decoder.decode(value, { stream: !done });
        let end: number;
        while ((end = buffer.indexOf("\n")) >= 0) {
          const line = buffer.slice(0, end).replace(/\r$/, ""); buffer = buffer.slice(end + 1);
          if (!line.startsWith("data:")) continue;
          const data = line.slice(5).trim();
          if (data === "[DONE]") return;
          const event = JSON.parse(data);
          if (event.error) throw new Error("Narrator stream error");
          if (Number.isInteger(event.usage?.completion_tokens)) options.onUsage?.(event.usage.completion_tokens);
          const text = event.choices?.[0]?.delta?.content;
          if (typeof text === "string") {
            total += text.length;
            if (total > 64000) throw new Error("Narrator output too large");
            yield text;
          }
        }
        if (buffer.length > 64000) throw new Error("Narrator stream record too large");
        if (done) throw new Error("Narrator stream ended without DONE");
      }
    } finally { await reader.cancel().catch(() => {}); reader.releaseLock(); }
  }
}
