# ZXTune

Cross-platform chiptunes player. Domains: chiptune, DSP, hardware emulation.

# Toolset

* git, GNU make
* C++20, STL

# Docs

- [Architecture](.agents/docs/architecture.md) - read when adding a library, changing build
  layout, or checking scope.
- [Conventions](.agents/docs/conventions.md) - read before writing C++, comments,
  refactoring, or touching `3rdparty/`.
- [Workflow](.agents/docs/workflow.md) - read before committing, reviewing, or starting an
  agent session.
- [Onboarding](.agents/docs/onboarding.md) - read when adding a doc, skill or rule.
- [Testing](.agents/docs/testing.md) - read when testing some functionality.

# Planning

Plans go to `.agents/plans/` (gitignored).

# Do / Don't for Agents

- DON'T change generated files (`.inc`, `*_api.h`, `*_api_dynamic.cpp`, `.qm`, `.mo`) in
  accessible directories
