import { AppError } from "../../shared/errors";

export function sse(req: Request, produce: (signal: AbortSignal, send: (event: string, data: unknown) => void) => Promise<void>): Response {
  const controller = new AbortController();
  const signal = AbortSignal.any([req.signal, controller.signal]);
  const encoder = new TextEncoder();
  let heartbeat: ReturnType<typeof setInterval>;
  const stream = new ReadableStream<Uint8Array>({
    start(output) {
      const write = (text: string) => { if (!signal.aborted) output.enqueue(encoder.encode(text)); };
      const send = (event: string, data: unknown) => write(`event: ${event}\ndata: ${JSON.stringify(data)}\n\n`);
      heartbeat = setInterval(() => write(": heartbeat\n\n"), 15000);
      void produce(signal, send).catch(error => {
        if (!signal.aborted) send("error", { error: { code: error instanceof AppError ? error.code : "internal", message: error instanceof AppError ? error.message : "Analysis failed", details: error instanceof AppError ? error.details : {} } });
      }).finally(() => { clearInterval(heartbeat); if (!controller.signal.aborted) output.close(); });
    },
    cancel() { clearInterval(heartbeat); controller.abort(); },
  });
  return new Response(stream, { headers: { "Content-Type": "text/event-stream", "Cache-Control": "no-cache", "X-Accel-Buffering": "no" } });
}
