import type { ChatMessage, GenerationOptions, ModelRuntime } from "./client";
import { LlamaServer } from "./llama-server";
import { OllamaRuntime } from "./ollama";
export type NarratorProvider = "auto" | "ollama" | "llama";
export class NarratorRuntime implements ModelRuntime {
  private selected: ModelRuntime | undefined;
  private failedOllama=false;
  private readonly ollama: OllamaRuntime;
  constructor(readonly llama: LlamaServer, private provider: NarratorProvider, contextSize=8192) { this.ollama=new OllamaRuntime(contextSize); }
  get state(){return this.selected?.state??"idle";}
  get modelHash(){return this.selected?.modelHash??`provider:${this.provider}`;}
  get modelFile(){return this.selected?.modelFile;}
  get loadMs(){return this.selected?.loadMs??0;}
  get peakMemoryBytes(){return this.selected?.peakMemoryBytes??null;}
  get promptTokens(){return this.selected?.promptTokens;}
  get error(){return this.selected?.error;}
  async ensureReady(signal:AbortSignal){
    if(this.selected){await this.selected.ensureReady(signal);return;}
    if(this.provider!=="llama"&&!this.failedOllama){try{await this.ollama.ensureReady(signal);this.selected=this.ollama;return;}catch{signal.throwIfAborted();this.failedOllama=true;}}
    this.selected=this.llama;await this.llama.ensureReady(signal);
  }
  async *generate(messages:ChatMessage[],options:GenerationOptions,signal:AbortSignal){await this.ensureReady(signal);try{yield* this.selected!.generate(messages,options,signal);}catch(error){if(this.selected===this.ollama&&!signal.aborted){this.failedOllama=true;this.selected=undefined;}throw error;}}
  async stop(){await Promise.all([this.ollama.stop(),this.llama.stop()]);this.selected=undefined;}
  async reconfigure(path:string,provider=this.provider){await this.stop();this.provider=provider;this.failedOllama=false;await this.llama.reconfigure(path);}
  async close(){await this.ollama.stop();await this.llama.close();this.selected=undefined;}
}
