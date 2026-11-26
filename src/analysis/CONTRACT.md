# Analysis Contract

`src/analysis` defines the immutable path model and the linear scanner that finds and
decomposes data regions by format decoders.

## Path

`Path` (`src/analysis/path.h`) is an immutable, delimiter-separated sequence of string
components; the delimiter is a template parameter. It exposes its serialized form, first
and last elements, and component views.
- `Append` returns a new path and accepts complex multi-component input.
- `Extract` returns the suffix when a prefix's whole components match the leading
  components; a partial single-component prefix does not match.
- `GetParent` drops the last component, or is null for the empty path.
- `Parse` rebuilds a path from serialized text; separators are caller conventions, not
  properties of `Path`.

## Result

`Result` (`src/analysis/result.h`) describes a detection outcome:
- `GetMatchedDataSize` is the processed size; 0 means no match at the start.
- `GetLookaheadOffset` is the next check offset; 0 normally means matched, but
  `CreateUnmatchedResult(0)` also yields 0, so zero alone is not proof of a match.

Factories create matched and unmatched results.

## Scanner

`Scanner` (`src/analysis/scanner.h`) composes archived, packed, image, and chiptune
decoders and walks a source through a `Target`.
- `Target::Apply` reports typed family containers and raw unmatched regions by offset.
- `CreateScanner` builds an instance.

The scanner is a linear region detector. The core service uses its own archive plugin
scanning path (`src/core/plugins/archives/raw_supp`); the two are not interchangeable.

## Invariants

- Paths are immutable; mutations return new objects.
- Path extraction compares whole components, not serialized prefixes.
- A scan reports both recognized and unrecognized regions.
- Lookahead offsets are relative to the current input and normally positive for misses;
  `CreateUnmatchedResult(0)` can produce 0.

Related: `../binary/CONTRACT.md`, `../formats/CONTRACT.md`, `../core/CONTRACT.md`. Out of
scope: concrete decoders and containers, core plugin registration and policy, and tooling.
