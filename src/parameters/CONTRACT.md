# Parameters Contract

`src/parameters` is the typed key/value model: read-only access, mutation, typed
descriptors, scope merging, and change tracking.

## Identifier

`Identifier` is a dot-separated hierarchical key. `StaticIdentifier` and `operator""_id`
build compile-time keys; `Name`, `RelativeTo`, `Append`, and `AsString` operate on text.
The engine root prefix is `zxtune` (`src/zxtune.h`).

## Access, mutation, container

- `Accessor`: `Version`, `FindInteger`, `FindString`, `FindData`, `Process`; missing values
  are `nullopt`/null.
- `Visitor` sets integer, string, and binary values.
- `Modifier` removes values.
- `Container` is both, with `Create`, `Clone`, and `CreateAdapter`; repeated assignment
  keeps only the last value.
- `Accessor::Version` is the change token; equal versions do not prove unchanged content
  (inserting an absent `0` or empty string can create an entry without advancing it).
  Changed versions require re-reading (`TrackingHelper`).

## Typed descriptors

`Value<Wire>` declares `Type` and a storage `Protocol`; descriptors add `Key` and optional
default/range.
- Integer protocol for integral, enum, and duration types; `IntType` is `int64_t`.
- String protocol for `StringType`.
- Binary protocol for `Binary::Data`, with no default.

`Parameter`, `Defaulted`, and `Ranged` concepts describe defaults and ranges. `Find`, `Get`,
`Validate`, `Set`, and `Remove` are the typed operations. `Get` returns the declared default
when absent; `Validate` checks the range but is not enforced by `Get`. Durations are raw
unit counts. `TrackingHelper` caches a version and reports change; `CreateMergedAccessor`
merges with first-source priority.

## Scopes

Global options, player-local parameters, and module properties are distinct accessors.
Renderer precedence is holder/module properties, then player-local parameters, then
process-global options. Resolution is per typed lookup: the first source with a value of
the requested type wins; a higher-priority other-typed value does not shadow.

Catalogues: core in `src/core/parameters.h` and `src/core/plugins/parameters.h`; sound in
`src/sound/parameters.h`, `src/sound/mixer_parameters.h`, and
`src/sound/backends/parameters.h`.

## Invariants

- Keys are namespaced identifiers, not free-form strings.
- Values are typed by protocol; binary is not converted to strings.
- Defaults and ranges are declared but not enforced on access.
- Merged accessors resolve by the first source with a value of the requested type.
- Version is not proof that content did not change.

Related: `../core/CONTRACT.md`, `../module/CONTRACT.md`, `../sound/CONTRACT.md`. Out of
scope: concrete catalogues, text serialization (`convert.h`), and configuration storage.
