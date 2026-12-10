import page from "./touch.html";
import { position } from "../../server/http/handlers/position";
import { warmUp } from "./warm";
const server = Bun.serve({ development: false, hostname: "127.0.0.1", port: Number(process.env.TOUCH_TEST_PORT ?? 3048), routes: {
  "/": page,
  "/api/position": async req => position(req),
  "/test/result": async req => { const result = await req.json(); console.log(JSON.stringify(result)); return Response.json({ ok: true }); },
}, fetch: () => new Response("Not found", { status: 404 }) });
await warmUp(server.url);
console.log(`Open ${server.url} for synthetic touch tap/drag/promotion checks. No engine or model is used.`);
process.once("SIGTERM", () => void server.stop(true));
