import { appendFileSync } from "node:fs";
import { outputFlag } from "./safe-output";
// Scripted transport fixture: no weights are loaded and no chess is evaluated.
if (process.argv.includes("--version")) { console.log("version: 8110 (fake-llama)"); process.exit(0); }
const value = (key: string) => process.argv.includes(key) ? process.argv[process.argv.indexOf(key) + 1] : undefined;
const log = outputFlag("--log"), requests = outputFlag("--requests"), scenario = value("--scenario") ?? "normal";
if (log) await Bun.write(log, JSON.stringify(process.argv.slice(2)) + "\n");
if (scenario === "load-crash") process.exit(1);
const server = Bun.serve({ hostname: "127.0.0.1", port: Number(value("--port")), async fetch(req) {
  if (new URL(req.url).pathname === "/health") return scenario === "load-stall" ? Response.json({ status: "loading" }, { status: 503 }) : Response.json({ status: "ok" });
  if (scenario === "crash") { setTimeout(() => process.exit(1), 5); return new Response(new ReadableStream({ start() {} })); }
  const body = await req.json();
  if (requests) appendFileSync(requests, JSON.stringify(body) + "\n");
  if (scenario === "generation-stall") return new Response(new ReadableStream({ start() {} }));
  const brief = body.messages.at(-1).content as string;
  const hybrid = brief.includes("40 words total");
  const text = hybrid ? "Focus on the verified ideas. Takeaway: compare the options before choosing your move." : scenario === "unsupported" ? "Your knight on h6 wins with Qh5#." : brief.split("Suggested talk-aloud script (preserve the concrete sequence and ending):\n")[1]?.split("\nAllowed coaching sentences:")[0]?.trim() || "Compare the verified ideas.";
  const encoder = new TextEncoder();
  return new Response(new ReadableStream({ start(out) {
    for (const chunk of text.match(/.{1,12}/gs) ?? []) out.enqueue(encoder.encode(`data: ${JSON.stringify({ choices: [{ delta: { content: chunk } }] })}\r\n\r\n`));
    out.enqueue(encoder.encode(`data: ${JSON.stringify({ usage: { completion_tokens: 30 }, choices: [] })}\n\ndata: [DONE]\n\n`)); out.close();
  } }), { headers: { "Content-Type": "text/event-stream" } });
} });
process.on("SIGTERM", () => { void server.stop(true).then(() => process.exit(0)); });

export {};
