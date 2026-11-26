# Agent and docs onboarding

## Layout

- `AGENTS.md` — canonical lean instructions; agents read it directly.
- `.agents/docs/` — governing docs, indexed from `AGENTS.md` with a "read when…" hook.
- `.agents/skills/<name>/SKILL.md` — project skills.
- `.agents/plans/` — gitignored planning directory.

## Adding an agent

Point the agent at `AGENTS.md` through its own entry-file mechanism. Agents that read
`AGENTS.md` natively need no setup. No agent-specific entry files are committed here.

## Adding a doc, skill or rule

Read this doc first, then:

- Doc: add it under `.agents/docs/` and index it in `AGENTS.md` with a one-line
  "read when…" hook.
- Skill: add `.agents/skills/<name>/SKILL.md`.
- Rule: put durable guidance in `AGENTS.md` or a governing doc, not in an agent-specific
  rules file.

## Hook test

After extracting or moving a doc, give a fresh session a task that needs it and check the
session opens it. A miss means the "read when…" hook is weak; tighten the hook.

## Symlinks on Windows

Git `core.symlinks` may be disabled and symlink creation needs Developer Mode. Use copies
or plain links where symlinks are unavailable.
