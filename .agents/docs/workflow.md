# Workflow

## Commits

Prefix titles only for end-user app or 3rdparty library changes (e.g. 'zxtune-qt: add new
feature', 'he: fix bug'). Describe large or non-trivial changes concisely and
comprehensively. Keep the title and each description line within 80 characters.

## Code review

Always review code in a separate subagent; reuse the same session and its handle across
turns for later iterations where possible (e.g. multiple iterations over same changes).
Final review should be always done in fresh session.

## Agent process

- Ask for explicit approval before editing code outside the task's direct scope. Explain why
  the change is needed, even if a reviewer requested it.
- Read every applicable AGENTS.md: repo-root and any nested one in your work directory.
  Injected root instructions don't substitute for verification.
- The skill tool injects a summary; after loading a skill, read the full `SKILL.md` on disk
  under `.agents/skills/<name>/` before acting.
- `glob` doesn't descend into dot-directories (`.agents/`, `.git/`) - confirm their
  contents with `ls -laR`.
- Log actions, decisions and context for complex or long-running tasks in
  `.agents/plans/`; don't rely on conversation history.
- When requirements change materially, recheck the entire feature diff. Remove complexity
  that served superseded requirements, and update affected tests and docs.
- DON'T treat a silent/empty result as proof of absence: verify the command succeeded
  (valid syntax, exit code, known-positive control).
