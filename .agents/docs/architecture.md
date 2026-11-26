# Architecture

## Applications

- [`zxtune123`](../../apps/zxtune123) — CLI
- [`zxtune-qt`](../../apps/zxtune-qt) — Qt 5 GUI
- [`zxtune-android`](../../apps/zxtune-android) — Android app

## Layers

- `include/` — foundational types; no domain-specific declarations.
- `src/` — each subdirectory is a library: Makefile + public API headers. Circular
  dependencies use a header-only interface layer; libraries in a cycle must change together
  in one change. Each library documents its contract in `src/<lib>/CONTRACT.md`.
  Propagate interface/contract changes through every affected call graph in the same
  change, including that contract and its callers.
- `3rdparty/` — third-party components; see [conventions](conventions.md).
- `make/` — GNU make scripts.

## Jumbo builds

Source combining is per-target via `jumbo.name`. ALL and ONLY sources with includes from
`3rdparty/` belong in `jumbo.excludes`. All sources should have different filenames upon
the library.

## Non-goals

- `samples/` — sample data
- `regression/` — regression data
- `l10n/` — localization files
