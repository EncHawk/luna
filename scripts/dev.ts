// M0 has no frontend bundle; add the bundler when the board ships in M1.
const server = Bun.spawn([process.execPath, "--watch", "server/index.ts"], { stdin: "inherit", stdout: "inherit", stderr: "inherit" });
for (const signal of ["SIGINT", "SIGTERM"] as const) process.once(signal, () => server.kill(signal));
process.exitCode = await server.exited;
export {};
