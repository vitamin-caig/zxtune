# Core Contract

`src/core` resolves data, opens/detects modules, and defines the plugin taxonomy. Depends
on `src/module`, `src/parameters`, `src/analysis`, `src/binary`, and registered format
plugins; no output backends.

## Service

`Service` (`src/core/service.h`) resolves a subpath and then opens/detects modules;
`Create` binds the global parameters accessor.
- `OpenModule` returns the holder and a `ModuleLocation` bound to the parsed source: its
  data is the consumed source, and its plugins chain ends with the player id and describes
  the resolved location, not the raw input. Throws on an unresolved subpath, no accepting
  player, or failed non-root additional files. Optional overrides are looked up by the
  resolved path, outrank plugin-produced properties, and are discarded for failed plugins.
- `DetectModules` reports modules and unknown regions with parsed-source-bound locations
  ending in the player id. Fatal errors throw; additional-file failures become unknown.
- Resolution (`src/core/src/service.cpp`) consumes the subpath component-wise through
  archive plugins, including players that also archive; empty means the root. Opening then
  tries every player; archive detection is attempted first.

## DataLocation

`BaseLocation` (`src/core/data_location.h`) is immutable `Data`/`Path`/`Plugins`, and
creation rejects null data. `DataLocation` wraps raw container data; `ModuleLocation`
wraps the parsed chiptune source. `Subpath` and `PluginsChain` are `Analysis::Path` with
`/` and `>` delimiters matching the module constants; paths are source-relative and
track/packing syntax is plugin-defined. Transformation helpers are in
`src/core/src/location.h`.

## Detection

`Module::DetectCallback` (extends `OverridesProvider`) receives locations, unknown data,
progress, and per-item overrides (`src/core/module_detect.h`). `PlayerDetectCallback`
supplies overrides and publishes modules with mutable properties; `ArchiveCallback` adds
unknown/progress/nested reporting (`src/core/plugins/*.h`). Service adapts the caller
callback and resolves additional files before forwarding.

## Plugins

`Plugin` exposes id, description, and capability mask; enumeration walks the registry
(`src/core/plugin.h`). `PlayerPlugin` detects in a location and opens raw data into a
holder plus parsed source; `ArchivePlugin` detects and opens a subpath into a nested
`DataLocation` (`src/core/plugins/*.h`). Both enumerate statically, and detection returns
`Analysis::Result`. Capability masks group by category/type/device/conversion/traits; ids
are not capabilities.

## Parameters

Names are in `Parameters::ZXTune::Core`/`::Plugins` (`src/core/parameters.h`,
`src/core/plugins/parameters.h`); descriptors derive from `Parameters::Value`.
`ChannelsMask` is `uint64_t`. The `Service::Create` accessor reaches plugins.

## Additional files

`AdditionalFilesSource`/`ResolveAdditionalFiles` (`src/core/additional_files_resolve.h`)
enumerate unresolved names and resolve them one at a time via the source, failing if a
pass makes no progress. The service resolves relative to the module parent path and caches
lookups. Failure throws from `OpenModule`; during detection it becomes unknown data.

## Invariants

Locations/containers outlive users; capability fields are masks. Subpath is opaque to
`Service`. Detection may report unknown data. Use `T::Ptr`; callbacks last only for the
call. A published `ModuleLocation` has a non-empty player-terminated chain and consumed
parsed source data.

Related: `../module/CONTRACT.md`, `../parameters/CONTRACT.md`, `../binary/CONTRACT.md`,
`../analysis/CONTRACT.md`, `../formats/CONTRACT.md`. Out of scope: decoder/container
grammars, registry internals, device emulation, rendering, audio output, URI naming.
