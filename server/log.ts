const ranks = { debug: 0, info: 1, warn: 2, error: 3 } as const;
type Level = keyof typeof ranks;
export function createLogger(level: Level, write: (line: string) => void = line => console.error(line)) {
  const log = (severity: Level, message: string, fields: Record<string, unknown> = {}) => {
    if (ranks[severity] < ranks[level]) return;
    write(JSON.stringify({ ...fields, time: new Date().toISOString(), level: severity, message }));
  };
  return {
    debug: (message: string, fields?: Record<string, unknown>) => log("debug", message, fields),
    info: (message: string, fields?: Record<string, unknown>) => log("info", message, fields),
    warn: (message: string, fields?: Record<string, unknown>) => log("warn", message, fields),
    error: (message: string, fields?: Record<string, unknown>) => log("error", message, fields),
  };
}
