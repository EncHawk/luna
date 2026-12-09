import { expect, test } from "bun:test";
import { createLogger } from "../../server/log";
test("logger filters severity and emits structured records", () => {
  const lines: string[] = [];
  const log = createLogger("warn", line => lines.push(line));
  log.debug("hidden"); log.info("hidden");
  log.warn("warning", { requestId: "abc", level: "spoofed" });
  log.error("failure");
  expect(lines).toHaveLength(2);
  expect(JSON.parse(lines[0]!)).toMatchObject({ level: "warn", message: "warning", requestId: "abc" });
  expect(Number.isNaN(Date.parse(JSON.parse(lines[0]!).time))).toBe(false);
});
