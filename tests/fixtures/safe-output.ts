import { existsSync, realpathSync, lstatSync } from "node:fs";
import { tmpdir } from "node:os";
import { dirname, isAbsolute, relative, resolve } from "node:path";

// Fixture output is optional; an invalid or absent flag can never become argv[0].
export function safeOutput(path: string | undefined): string | undefined {
  if (path === undefined) return undefined;
  if (!path || path.startsWith("--") || !isAbsolute(path)) throw new Error("Fixture output requires an absolute path inside a test temp directory");
  const parent = realpathSync(dirname(path));
  const roots = [realpathSync(tmpdir()), realpathSync("/tmp")];
  const inside = roots.some(root => { const rel = relative(root, parent); return rel !== "" && !rel.startsWith("..") && !isAbsolute(rel); });
  if (!inside || existsSync(path) && (!lstatSync(path).isFile() || realpathSync(path) !== resolve(parent, path.split("/").at(-1)!))) throw new Error("Fixture output must stay inside a test temp directory, without symlinks");
  return resolve(parent, path.split("/").at(-1)!);
}
export function outputFlag(flag: string, argv = process.argv): string | undefined {
  const index = argv.indexOf(flag); if (index < 0) return undefined;
  if (!argv[index + 1]) throw new Error(`Missing fixture output path after ${flag}`);
  return safeOutput(argv[index + 1]);
}
