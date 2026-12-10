import page from "./board-features.html";
import { position } from "../../server/http/handlers/position";
import { warmUp } from "./warm";
// Loopback-only harness: production Board + position API, no engine, model or database.
const server = Bun.serve({ development: false, hostname: "127.0.0.1", port: Number(process.env.BOARD_TEST_PORT ?? 3049), routes: {
  "/": page,
  "/api/position": async req => position(req),
  "/test/result": async req => { const result = await req.json(); console.log(JSON.stringify(result)); return Response.json({ ok: true }); },
}, fetch: () => new Response("Not found", { status: 404 }) });
await warmUp(server.url);
console.log(`Open ${server.url} for board feature checks (shapes, drag ghost, animation, promotion picker, coordinates, themes, sounds, shortcuts). No engine or model is used.`);
process.once("SIGTERM", () => void server.stop(true));
process.once("SIGINT", () => { void server.stop(true); process.exit(0); });
