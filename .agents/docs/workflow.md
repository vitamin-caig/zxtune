# Workflow

## Commits

Prefix titles only for end-user app or 3rdparty library changes (e.g. 'zxtune-qt: add new
feature', 'he: fix bug'). Describe large or non-trivial changes concisely and
comprehensively.

The versioned `commit-msg` hook in `.github/hooks` checks message width. It
uses the default or configured cleanup mode and treats any matching cut line
in an edited draft as the end of the message. Per-command `--cleanup` overrides
and automatically chosen comment characters may differ from what the hook sees.
Use `GIT_EDITOR=true`, not `GIT_EDITOR=:`, for a no-op editor: Git also uses `:`
to signal that no editor was invoked. The hook requires Python 3. Enable it
once per clone:

```sh
git config --local core.hooksPath .github/hooks
```

This changes where Git looks for all hooks. If you already use local hooks,
have your existing `commit-msg` hook invoke this one instead. GitHub does not
run this local hook.

Before committing, check the staged paths against the intended scope. Afterward,
verify the expected files are in `HEAD`; compare any committed generated output
with fresh output from the documented invocation without overwriting local copies.

## Following a precedent

When a task names an existing implementation as a model, trace the relevant
behavior before editing. For generated artifacts, check what is tracked, what
enables regeneration, how consumers reach the generation rule, and what a clean
checkout needs. If packaging uses the artifact directly, check what it ships and
where it gets the file. If examples differ, pick the closest one and record why.
Match it by default; justify deviations against a concrete requirement in the
review notes. Verify clean-checkout behavior and regeneration order in the affected
build modes.

Use a disposable worktree when the check needs isolation, not by default. It
does not refresh source-adjacent outputs in the main worktree. When checking in
a generated artifact without overwriting the local copy, verify and stage fresh
output produced outside the worktree. If the local copy still differs from
`HEAD` at handoff, say so and give the exact restore or regeneration command.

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
