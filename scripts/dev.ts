// Bun's HTML route bundles TSX/CSS and reloads the frontend; --watch restarts server code.
const server = Bun.spawn([process.execPath, "--watch", "server/index.ts"], {
  env: { ...process.env, NODE_ENV: "development" }, stdin: "inherit", stdout: "inherit", stderr: "inherit",
});
for (const signal of ["SIGINT", "SIGTERM"] as const) process.once(signal, () => server.kill(signal));
process.exitCode = await server.exited;
export {};
