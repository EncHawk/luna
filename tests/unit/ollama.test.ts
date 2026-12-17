import { expect, test } from "bun:test";
import { OllamaRuntime, installedOllama } from "../../server/narrator/ollama";
import { NarratorRuntime } from "../../server/narrator/provider";
import type { LlamaServer } from "../../server/narrator/llama-server";
import { loadConfig } from "../../server/config";
const tags={models:[{name:"gemma4:e2b",digest:"fixture-digest"}]};
test("Ollama defaults and streaming request: thinking off,8192 context,2m idle; no lifecycle API calls",async()=>{
 const original=globalThis.fetch,requests:{url:string;body:any}[]=[];
 globalThis.fetch=(async(url: string | URL | Request,init?: RequestInit)=>{
  const path=String(url);requests.push({url:path,body:init?.body?JSON.parse(String(init.body)):null});
  if(path.endsWith("/api/tags"))return Response.json(tags);
  const encoder=new TextEncoder(),wire=JSON.stringify({message:{content:"You played Rd2. "},done:false})+"\n"+JSON.stringify({message:{content:"Look at the reply."},done:true,eval_count:12,prompt_eval_count:1400,load_duration:1000000});
  return new Response(new ReadableStream({start(c){for(let i=0;i<wire.length;i+=7)c.enqueue(encoder.encode(wire.slice(i,i+7)));c.close();}}));
 }) as unknown as typeof fetch;
 try{
  const runtime=new OllamaRuntime(1024);let text="",usage=0; const jsonSchema={type:"object",properties:{factIds:{type:"array",items:{type:"string"}}},required:["factIds"],additionalProperties:false};
  for await(const delta of runtime.generate([{role:"system",content:"Coach"},{role:"user",content:"Position"}],{maxTokens:256,temperature:.3,jsonSchema,onUsage:n=>usage=n},new AbortController().signal))text+=delta;
  expect(text).toBe("You played Rd2. Look at the reply.");expect(usage).toBe(12);expect(runtime.promptTokens).toBe(1400);expect(runtime.loadMs).toBe(1);
  expect(requests[1]!.body).toMatchObject({model:"gemma4:e2b",think:false,stream:true,keep_alive:"2m",format:jsonSchema,options:{num_ctx:8192,num_predict:256}});
  await runtime.stop();expect(requests).toHaveLength(2);
  expect(loadConfig({})).toMatchObject({NARRATOR_MODE:"template",NARRATOR_PROVIDER:"auto",NARRATOR_CTX:8192});
 }finally{globalThis.fetch=original;}
});
test("Ollama rejects reasoning, missing done and redirects, and missing model remains unavailable",async()=>{
 const original=globalThis.fetch;
 try{
  for(const wire of [JSON.stringify({message:{thinking:"unexpected",content:"ignore"},done:true}),JSON.stringify({message:{content:"truncated"},done:false})]){
   globalThis.fetch=(async(url: string | URL | Request)=>String(url).endsWith("/api/tags")?Response.json(tags):new Response(wire)) as unknown as typeof fetch;
   const runtime=new OllamaRuntime();await expect((async()=>{for await(const _ of runtime.generate([],{maxTokens:10,temperature:0},new AbortController().signal)){} })()).rejects.toThrow();
  }
  globalThis.fetch=(async()=>Response.json({models:[]})) as unknown as typeof fetch;
  expect((await installedOllama()).available).toBe(false);
 }finally{globalThis.fetch=original;}
});
test("automatic provider prefers installed Gemma, otherwise uses explicit GGUF; close never touches daemon",async()=>{
 const original=globalThis.fetch;let available=true,starts=0,closes=0;
 globalThis.fetch=(async()=>Response.json(available?tags:{models:[]})) as unknown as typeof fetch;
 const llama={state:"ready",modelHash:"gguf",loadMs:0,peakMemoryBytes:null,async ensureReady(){starts++;},async stop(){},async close(){closes++;},async reconfigure(){}} as unknown as LlamaServer;
 try{
  const auto=new NarratorRuntime(llama,"auto");await auto.ensureReady(new AbortController().signal);expect(auto.modelHash).toBe("ollama:fixture-digest");expect(starts).toBe(0);await auto.close();
  available=false;const fallback=new NarratorRuntime(llama,"auto");await fallback.ensureReady(new AbortController().signal);expect(fallback.modelHash).toBe("gguf");expect(starts).toBe(1);await fallback.close();
  const explicit=new NarratorRuntime(llama,"llama");available=true;await explicit.ensureReady(new AbortController().signal);expect(explicit.modelHash).toBe("gguf");await explicit.close();expect(closes).toBe(3);
 }finally{globalThis.fetch=original;}
});
