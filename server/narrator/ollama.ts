import { assertDirectLocalRequests, type ChatMessage, type GenerationOptions, type ModelRuntime, type ToolCall, type ToolChat, type ToolChatMessage } from "./client";
export const OLLAMA_ORIGIN = "http://127.0.0.1:11434";
export const OLLAMA_MODEL = "gemma4:e2b";
export async function installedOllama(signal?: AbortSignal, name = OLLAMA_MODEL) {
  try {
    assertDirectLocalRequests();
    const response = await fetch(`${OLLAMA_ORIGIN}/api/tags`, { signal: AbortSignal.any([AbortSignal.timeout(1500), ...(signal ? [signal] : [])]), redirect: "error" });
    if (!response.ok) return { available: false, model: name, digest: null as string | null };
    const data = await response.json(), model = data.models?.find((m: { name?: string; model?: string }) => [name, `${name}:latest`].includes(m.name ?? m.model ?? ""));
    return { available: !!model, model: name, digest: typeof model?.digest === "string" ? model.digest : null };
  } catch { signal?.throwIfAborted(); return { available: false, model: name, digest: null as string | null }; }
}
/** Talks only to an existing local daemon/model. Never pulls, stops or deletes either. */
export class OllamaRuntime implements ModelRuntime, ToolChat {
  state = "idle"; modelHash: string; modelFile: string;
  loadMs = 0; peakMemoryBytes = null; promptTokens: number | undefined; error: string | undefined;
  private requests = new Set<AbortController>();
  constructor(readonly contextSize = 8192, readonly model = OLLAMA_MODEL, private readonly setupHint = "using the existing GGUF or template fallback") { this.modelHash = `ollama:${model}`; this.modelFile = `Ollama ${model}`; }
  async ensureReady(signal: AbortSignal) {
    signal.throwIfAborted(); if(this.state === "ready")return;
    const model=await installedOllama(signal,this.model);
    if(!model.available)throw new Error(`Ollama ${this.model} is not installed/running; ${this.setupHint}`);
    this.modelHash=`ollama:${model.digest??this.model}`;this.state="ready";this.error=undefined;
  }
  async *generate(messages: ChatMessage[], options: GenerationOptions, signal: AbortSignal) {
    await this.ensureReady(signal); assertDirectLocalRequests();
    const controller=new AbortController();this.requests.add(controller);
    let reader: ReadableStreamDefaultReader<Uint8Array> | undefined;
    try {
      const response=await fetch(`${OLLAMA_ORIGIN}/api/chat`, {method:"POST",headers:{"Content-Type":"application/json"},redirect:"error",signal:AbortSignal.any([signal,controller.signal]),body:JSON.stringify({model:this.model,messages,stream:true,think:false,keep_alive:"2m",...(options.jsonSchema?{format:options.jsonSchema}:{}),options:{num_ctx:Math.max(8192,this.contextSize),num_predict:options.maxTokens,temperature:options.temperature}})});
      if(!response.ok||!response.body)throw new Error(`Ollama HTTP ${response.status}`);
      reader=response.body.getReader();const decoder=new TextDecoder();let buffer="",total=0,done=false;
      const parse=(line:string)=>{const event=JSON.parse(line);if(event.error)throw new Error(`Ollama: ${event.error}`);if(event.message?.thinking)throw new Error("Ollama returned thinking despite think:false");
        if(event.done){done=true;if(Number.isInteger(event.eval_count))options.onUsage?.(event.eval_count);if(Number.isInteger(event.prompt_eval_count))this.promptTokens=event.prompt_eval_count;this.loadMs=Number(event.load_duration??0)/1e6;}
        const content=event.message?.content??"";if(typeof content!=="string")throw new Error("Invalid Ollama text");total+=content.length;if(total>64000)throw new Error("Ollama output too large");return content;};
      while(true){const chunk=await reader.read();buffer+=decoder.decode(chunk.value,{stream:!chunk.done});let end:number;
        while((end=buffer.indexOf("\n"))>=0){const line=buffer.slice(0,end).trim();buffer=buffer.slice(end+1);if(line){const content=parse(line);if(content)yield content;}}
        if(done)break;
        if(buffer.length>64000)throw new Error("Ollama record too large");
        if(chunk.done){if(buffer.trim()){const content=parse(buffer);if(content)yield content;}if(!done)throw new Error("Ollama stream ended without done");break;}
      }
    }catch(error){this.error=error instanceof Error?error.message:String(error);throw error;}
    finally{this.requests.delete(controller);await reader?.cancel().catch(()=>{});reader?.releaseLock();}
  }
  /** One non-streamed turn that may come back as tool calls instead of text. */
  async chat(messages: ToolChatMessage[], options: GenerationOptions & { tools?: unknown[] }, signal: AbortSignal) {
    await this.ensureReady(signal); assertDirectLocalRequests();
    const controller = new AbortController(); this.requests.add(controller);
    try {
      const response = await fetch(`${OLLAMA_ORIGIN}/api/chat`, { method: "POST", headers: { "Content-Type": "application/json" }, redirect: "error", signal: AbortSignal.any([signal, controller.signal]),
        body: JSON.stringify({ model: this.model, messages, stream: false, think: false, keep_alive: "2m", ...(options.tools?.length ? { tools: options.tools } : {}), options: { num_ctx: Math.max(8192, this.contextSize), num_predict: options.maxTokens, temperature: options.temperature } }) });
      if (!response.ok) throw new Error(`Ollama HTTP ${response.status}`);
      const data = await response.json();
      if (data.error) throw new Error(`Ollama: ${data.error}`);
      if (Number.isInteger(data.eval_count)) options.onUsage?.(data.eval_count);
      if (Number.isInteger(data.prompt_eval_count)) this.promptTokens = data.prompt_eval_count;
      const content = typeof data.message?.content === "string" ? data.message.content : "";
      const toolCalls: ToolCall[] = (Array.isArray(data.message?.tool_calls) ? data.message.tool_calls : []).flatMap((c: { function?: { name?: unknown; arguments?: unknown } }) =>
        typeof c.function?.name === "string" ? [{ name: c.function.name, arguments: c.function.arguments && typeof c.function.arguments === "object" ? c.function.arguments as Record<string, unknown> : {} }] : []);
      return { content, toolCalls };
    } catch (error) { this.error = error instanceof Error ? error.message : String(error); throw error; }
    finally { this.requests.delete(controller); }
  }
  async stop(){for(const c of this.requests)c.abort(new Error("Explanation stopped"));this.requests.clear();this.state="idle";}
}
