# Native Engine Gateway

The app's only adapter to the ZXTune C++ engine: loads the native library, converts app
data into engine operations, and exposes Tracks, Renderers, Properties, Detection, Plugins
and Pictures to other contexts. In-process; owns no user-facing workflow.

Paths are relative to `apps/zxtune-android/zxtune/src/main/java/app/zxtune/`; JNI paths
to `apps/zxtune-android/zxtune/src/main/`; upstream `src/...` to the repository root.

## Responsibilities

Owns engine loading, input conversion, Tracks and Renderers, metadata and Properties,
Detection, Additional Files, Plugins and native-handle lifetime, detailed below.

Not responsibilities: URI schemes and roots, playback state, user settings persistence,
cover-art storage, UI, analytics policy.

## Engine Boundary Contract

The engine is external and does not know app contexts. Upstream authority:
`src/core/CONTRACT.md`, `src/module/CONTRACT.md`, `src/parameters/CONTRACT.md`,
`src/sound/CONTRACT.md`, `src/formats/CONTRACT.md`. This context adapts those concepts to
app-facing models; the gaps below are what consumers must account for.

### Location and Subpath

- App Locations store the data URI and Subpath in the URI fragment, and expose the data
  location, subpath, track index, virtual filename and archive entry name.
- App code parses and persists `/`, `#N` and `+un`; the plugin chain is lost. `#N` is
  1-based while the engine track index is 0-based; the app keeps the raw component.
- Subpath syntax is defined by this contract. Parsing exists in `Identifier`, VFS and
  Scanner, a known seam new contexts must not extend or add their own.
- Refs: `core/Identifier.kt`, `fs/archives/DirEntry.kt`, `fs/VfsArchive.java`,
  `coverart/CoverartService.kt`; upstream `src/core/data_location.h`,
  `src/module/attributes.h`, `src/core/plugins/players/multitrack_plugin.cpp`,
  `src/formats/archived/multitrack/src/filename.cpp`.

### Buffer ownership

- Raw JNI inputs must be direct `ByteBuffer`s with positive capacity; JNI uses address and
  capacity and ignores `position` and `limit`. `Core.makeDirectBuffer` rejects a non-zero
  position and copies non-direct buffers.
- The native container keeps a global reference to the input buffer, so callers must keep
  its contents valid and immutable while a derived Module, Location or handle lives.
- Only `loadModuleData`'s `onData` receives a borrowed direct `ByteBuffer` over a const
  native view, valid only during the callback and read-only. `DetectCallback.onPicture`
  receives a copied `ByteArray`; `onModule` a Module handle.

### Metadata and state

- `core.Module` exposes duration and optional Pattern Presentation. Pattern lookup retains
  the native module for the request and returns null when unsupported or released.
- `core.Player.trackPosition` exposes the optional six-field Tracking State for the
  renderer's next block, not the audio at the output head.
- `core.Player` exposes position, a frame-limited render (`offset`, `size`), spectrum capture,
  performance and progress. `position` is the first sample of the current chunk/frame and
  the seek target; mid-frame position is interpolated by the caller from returned sample
  counts. `render` writes at most the current native chunk and never advances to the next
  chunk; zero for a positive request means end of stream, and a short positive return is a
  chunk boundary. A zero-`size` render stages the next chunk without consuming it or
  changing the reported position or loop marker, and returns the staged sample count; a seek
  drops the staged chunk. `renderedLoop` is the chunk's native loop marker. The legacy
  full-buffer adapter loops renders until the buffer is full or the stream ends. Rewind is a
  position seek to zero. Progress derives from rendered sample
  count and may exceed 100%.
- `render` never analyzes PCM. `analyze(levels)` handles the last returned PCM batch once, before
  another render (including priming) or seek. It writes only the latest completed window from that
  batch, with one log band per byte (1–96), and does not report the exact window end. The first
  window ends at frame 2,048, then windows follow at 25 per second of PCM. Seek, loop, skipped PCM
  and analysis failures restart the window and cadence. Band-count changes do not. Zero means no
  new snapshot; `-1` means analysis failed without affecting the PCM already returned. An invalid
  array size leaves the batch available for retry.
  The Engine stages the pre-render state with each chunk, including on priming.
- Track metadata is read-only; a Renderer is single-owner.
- Refs: `core/Module.kt`, `core/Player.kt`, `core/jni/JniPlayer.kt`; upstream
  `src/module/information.h`, `src/module/renderer.h`, `src/module/state.h`.

### Properties and Options

- Properties are string-keyed; only `zxtune.sound.looped` and
  `zxtune.core.channels_mask` are typed. Defaults, ranges and binary values are not
  modelled; settings duplicate the catalogue in XML and code.
- The channels mask is `int` in the UI but `uint64_t` upstream; binary reads for player
  and options return defaults.
- Engine Options are process-global and mutable. Android's accessor wrapper serializes
  `Version`, lookups, `Process` and mutations; `Process` visits a cloned snapshot outside
  the lock. `MainService` seeds them asynchronously, one key at a time, after library load;
  other entry points may see defaults, partial or stale values, but not a data race.
- Renderer parameter precedence: module/holder properties, then player-local parameters,
  then process-global Options.
- Refs: `core/Properties.kt`, `preferences/RawPropertiesAdapter.kt`,
  `ui/SoundControlFragment.kt`, `core/jni/JniPlayer.kt`; upstream
  `src/sound/parameters.h`, `src/core/parameters.h`, `src/parameters/value.h`; JNI
  `apps/zxtune-android/zxtune/src/main/jni/player.cpp`.

### Plugins, Additional Files, sound and pictures

- Plugin enumeration exposes shifted device bits and a container type. Category, module
  type, conversions and traits are lost, so the app reclassifies device families from
  flattened values.
- Every `core.Module` implements Additional Files; `Core` resolves names through VFS. JNI
  returns `null` for both "unsupported" and "nothing unresolved", so the resolution loop
  and top-level heuristic are reimplemented in the app.
- `Scanner.loadExact` opens one concrete Location without Detection. It reuses the
  archive cache only for nonempty Subpaths. `Core` owns the Module until it resolves
  root Additional Files and registers embedded artwork; failures release the Module.
- If C++ detects a module but Additional Files resolution leaves a null holder, JNI
  rejects the null handle as `IllegalArgumentException`, not `ResolvingException`;
  Scanner's archive fallback catches only `ResolvingException`.
- Renderer output is stereophonic signed 16-bit; analyzer levels are 0..100. The app caps
  system output at 48 kHz and the engine resamples fixed-rate plugins. Android does not
  use `src/sound/backends`: the app owns Transport and system audio output while native
  creates modules and renderers.
- `onPicture` returns bytes; JNI sniffs PNG/JPEG up to 2 MB and Cover Art stores the
  result. Pictures carry no source kind or module association; image detection lives in
  JNI rather than upstream.
- The Android detect API takes progress separately. JNI creates empty initial properties,
  wraps progress, and does not expose the decoder, initial properties or non-picture
  unknown data. The app branches on an empty Subpath and builds its own archive index.
- Refs: `core/jni/Plugins.kt`, `PluginsProvider.java`, `core/AdditionalFiles.kt`,
  `core/Core.java`, `core/Player.kt`, `core/jni/JniPlayer.kt`,
  `device/sound/SoundOutputPcmTarget.kt`, `core/jni/DetectCallback.kt`,
  `coverart/CoverartService.kt`; upstream `src/core/plugin_attrs.h`,
  `src/module/additional_files.h`, `src/core/additional_files_resolve.h`,
  `src/sound/sample.h`, `src/sound/analyzer.h`, `src/sound/parameters.h`,
  `src/module/attributes.h`; JNI `apps/zxtune-android/zxtune/src/main/jni/plugin.cpp`,
  `apps/zxtune-android/zxtune/src/main/jni/module.cpp`.
- Detection refs: `core/jni/DetectCallback.kt`, `core/jni/Api.kt`, `core/Scanner.java`,
  `fs/archives/ArchivesService.java`; upstream `src/core/module_detect.h`,
  `src/core/plugins/player_plugin.h`; JNI
  `apps/zxtune-android/zxtune/src/main/jni/module.cpp`.
- A `Scanner.Callback` can end directory and playlist expansion between entries. The
  current native scan still finishes; the callback owns every Module delivered to it.

## Entities

DDD-lite: only lifecycle-bearing objects are aggregates.

- Aggregate root: **Engine Runtime** (process scope) — loaded API, global Engine
  Options, and the native-handle registry. Process lifetime; no persistence.
- Entity: **Engine Track** (`core.Module`) — identified by Location and represented by an
  Engine Module handle; immutable metadata; creates Renderers. Not `playback.Track`,
  an app-level metadata snapshot.
- Entity: **Renderer** (`core.Player`) — per-playback mutable state; owned by the
  Playback Session, not this context.
- Value objects: Location, Subpath, Module Info, Module Attribute, Engine Properties,
  Engine Options, Plugin Descriptor, Additional File Set, Picture.
- Operations, not aggregates: Detection, plugin enumeration, Additional File resolution.

## Invariants

- The native library loads once per process; new code uses the async loader, not the
  blocking `instance()`.
- Every native handle is released explicitly or by GC cleanup; no use after release.
- Detection's unknown-data channel only emits PNG/JPEG pictures up to 2 MB; other unknown
  data is not reported to the app.

## Ports

No IPC ports; the gateway is an in-process adapter. Contract surface:

- `Api`: `loadModule`, `loadModuleData`, `detectModules`, `enumeratePlugins`,
  `getOptions`.
- `Module` and `Player` handles; `DetectCallback`.
- Engine Options accessor.

The Plugins Port (`content://${applicationId}.plugins`) republishes plugin enumeration;
it is owned by System Services and backed by this context.

## Owned state

- Durable: none.
- In-process: loaded native API, native-handle registry, global Engine Options mirror.
- Not owned here: Engine Options persistence (Preferences & Settings), Track and Picture
  caches (Cover Art, Remote Catalogs), playback position (Playback).

## Code map

- `core/` — Identifier, Core, Scanner, Module, Player, Properties, ModuleAttributes,
  AdditionalFiles.
- `core/jni/` — Api/JniApi, JniModule, JniPlayer, JniOptions, JniGC, DetectCallback,
  Plugins.
- `jni/` — C++ bridge: module.cpp, player.cpp, plugin.cpp, global_options.cpp,
  storage.h, binary.cpp.
- Upstream authority: `src/core/CONTRACT.md`, `src/module/CONTRACT.md`,
  `src/parameters/CONTRACT.md`, `src/sound/CONTRACT.md`, `src/formats/CONTRACT.md`.

## Seams and simplification candidates

| # | Candidate | Impact | Effort | Risk |
| --- | --- | --- | --- | --- |
| 1 | Introduce typed boundary models for Location/Subpath, Module Info, Plugin Descriptor, Parameter schema, Sound format and Picture. | High | Medium | Medium |
| 2 | Move all Subpath parsing and serialization into one gateway component. | High | Medium | Low |
| 3 | Expose full Module Info, including loop duration and track layout. | Medium | Low | Low |
| 4 | Bind Engine Properties to a schema and support binary values. | High | Medium | Medium |
| 5 | Expose the full plugin taxonomy and remove bit shifting and family reclassification. | Medium | Low | Low |
| 6 | Make Additional Files capability explicit with a distinct unsupported sentinel; settle resolution ownership. | Medium | Medium | Medium |
| 7 | Define one typed Sound format/spectrum boundary across JNI. | Medium | Low | Low |
| 8 | Give Pictures a source kind and module association; detect them upstream. | Medium | Low | Low |
| 9 | Pass decoder and initial properties through Detection; stop empty-Subpath branching. | Medium | Medium | Medium |
| 10 | Retire blocking `Api.instance()` and the process-global GC loop for a scoped runtime. | Medium | Medium | Low |

## Open questions

- Remove the app-side 48 kHz cap and pass the system rate to the Engine?
- Expose 1-based `#N` and 0-based track index separately?
- Keep archive indexing app-owned, or move it behind an engine capability?
- Accept progress over 100%, or follow engine state?
- Put Additional File resolution in the engine, the app, or a typed port?

## Related contexts

- VFS & Browsing — supplies data; consumes Detection and archive results.
- Playback — consumes Renderers.
- Playlist — consumes Track metadata.
- Cover Art — consumes Pictures.
- Preferences & Settings — supplies and persists Engine Options.
- System Services — publishes the Plugins Port and runs import.

## Glossary

See `GLOSSARY.md`.
