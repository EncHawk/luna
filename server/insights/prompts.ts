import { readFileSync } from "node:fs";

/**
 * Versioned prompts from the top-level prompts/ folder (see prompts/README.md). Every caller loads
 * a pinned version, so a file that was trained on or benchmarked never changes under it.
 */
export const PROMPT_VERSIONS = {
  insights: "v1",
  "move-numbers": "v1",
  "coach-chat": "v2",
  "analyse-tool": "v1",
  "bench-lines": "v2",
} as const;
export type PromptName = keyof typeof PROMPT_VERSIONS;

export interface PromptFile { name: string; version: string; description: string; vars: string[]; body: string }
const cache = new Map<string, PromptFile>();

/** Paragraph lines join with spaces, blank lines become one newline (prompts/README.md). */
export function parsePrompt(source: string, where = "prompt"): PromptFile {
  const match = /^---\n([\s\S]*?)\n---\n([\s\S]*)$/.exec(source.replace(/\r\n/g, "\n"));
  if (!match) throw new Error(`${where}: missing frontmatter`);
  const meta = Object.fromEntries(match[1]!.split("\n").map(l => /^(\w+):\s*(.*?)\s*(?:#.*)?$/.exec(l)).filter(m => m).map(m => [m![1]!, m![2]!]));
  if (!meta.name || !meta.version) throw new Error(`${where}: frontmatter needs name and version`);
  const body = match[2]!.trim().split(/\n\s*\n/).map(p => p.split("\n").map(l => l.trim()).join(" ")).join("\n");
  return { name: meta.name, version: meta.version, description: meta.description ?? "", vars: (meta.vars ?? "").split(",").map(v => v.trim()).filter(Boolean), body };
}

export function promptFile(name: string, version: string): PromptFile {
  const key = `${name}@${version}`, cached = cache.get(key);
  if (cached) return cached;
  if (!/^[a-z0-9-]+$/.test(name) || !/^v\d+$/.test(version)) throw new Error(`Bad prompt id ${key}`);
  const file = parsePrompt(readFileSync(new URL(`../../prompts/${name}/${version}.md`, import.meta.url), "utf8"), `prompts/${name}/${version}.md`);
  if (file.name !== name || file.version !== version) throw new Error(`prompts/${name}/${version}.md declares ${file.name}@${file.version}`);
  cache.set(key, file);
  return file;
}

/** The pinned version of a prompt, with its {{vars}} filled in. */
export function prompt(name: PromptName, vars: Record<string, string> = {}, version: string = PROMPT_VERSIONS[name]): string {
  const file = promptFile(name, version);
  for (const v of file.vars) if (vars[v] === undefined) throw new Error(`prompts/${name}/${version}.md needs {{${v}}}`);
  return file.body.replace(/\{\{(\w+)\}\}/g, (_, v: string) => {
    if (!file.vars.includes(v)) throw new Error(`prompts/${name}/${version}.md uses undeclared {{${v}}}`);
    return vars[v]!;
  });
}
