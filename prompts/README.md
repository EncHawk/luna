# Prompts

Every prompt Luna sees lives here, one folder per prompt, one file per version, like a skill:

```
prompts/
  <name>/
    v1.md      frozen once shipped or trained on
    v2.md      the next revision, side by side
```

Each file starts with frontmatter, then the prompt body:

```markdown
---
name: coach-chat
version: v1
description: One line on what the prompt is for.
used_by: the code that loads it
vars: brief, paired_lines        # optional {{placeholders}} the caller must fill
---
Prompt text...
```

Code loads a pinned version with `prompt(name, version, vars)` from `server/insights/prompts.ts`.
The pins live in one place, `PROMPT_VERSIONS` in that file, so changing a prompt is always a new
file and a one-line pin change, never an edit to a file something was trained or benchmarked on.

## How the body becomes text

- Lines inside a paragraph are joined with single spaces, so long sentences can wrap in the file.
- A blank line between paragraphs becomes one newline.
- `{{name}}` is replaced by the caller's value after that, so values keep their own newlines.
  A missing value is an error.

## Rules

- **Never edit a version that was trained on or benchmarked.** `insights/v1` is the exact system
  prompt Luna was fine-tuned on: a unit test pins its hash.
- A new version of a prompt the benchmark uses needs a new `BENCH_VERSION` and a new baseline
  (`bun run eval:luna`), or reports stop being comparable.
