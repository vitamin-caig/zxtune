# Native Engine Gateway

The boundary between the Android app and the ZXTune C++ engine. It translates engine
modules, renderers, properties, detection, plugins and pictures into app-facing
contracts.

## Language

**Engine Gateway**:
The Android-side boundary that loads the engine and exposes its module, renderer,
property, detection and plugin contracts.
_Avoid_: Core, JNI layer, native wrapper

**Engine Boundary Contract**:
The consumer-side, thin model of engine concepts that app contexts depend on.
_Avoid_: shared kernel, native API, engine domain model

**Engine Runtime**:
The process-scoped lifetime and global state of the Engine Gateway.
_Avoid_: native state, JNI context

**Engine Track**:
A playable music unit produced by the engine, represented by an Engine Module handle. Not
`playback.Track`, an app-level metadata snapshot.
_Avoid_: Track (bare), Item, song, tune, module (bare)

**Engine Module**:
The engine handle for a Track; it exposes read-only properties and creates Renderers.
_Avoid_: module object, holder

**Renderer**:
A stateful engine object that renders one Track at a requested sample rate. Renders are
counted, staged and frame-limited: one call returns at most the current chunk. Rewind is a
position seek to zero.
_Avoid_: Player, module player

**Renderer Priming**:
Staging PCM in a Renderer without consuming samples or advancing its reported position.

**Rendered Loop**:
The engine loop iteration marker of the current chunk/frame.
_Avoid_: loop count, repeat index

**Tracking State**:
Optional tracker position reported for the renderer's next block, not the output head.

**Pattern Presentation**:
Optional display text for a pattern, requested from the Engine Module.

**Location**:
The address of engine data: a data source plus an optional Subpath.
_Avoid_: Identifier, path, URI

**Subpath**:
The part of a Location that addresses nested data or a Track inside a container.
_Avoid_: fragment, inner path

**Module Info**:
Immutable metadata of a Track: duration, loop duration and optional track layout.
_Avoid_: information, length

**Module Attribute**:
A named metadata field of a Track, such as title, author, channels or size.
_Avoid_: property, tag

**Engine Properties**:
The read-only typed key/value view of a Track or Renderer.
_Avoid_: parameters, settings

**Engine Options**:
Process-global mutable typed settings that affect Detection and rendering. Android's
accessor wrapper serializes access; `MainService` still seeds them asynchronously and
non-atomically, so other entry points may use defaults, partial values or stale values.
_Avoid_: global parameters, global options

**Plugin**:
An engine component that detects, opens or decomposes data.
_Avoid_: decoder, codec

**Plugin Capability**:
A bitmask describing a Plugin's category, module type/device/conversion or container
type/traits.
_Avoid_: plugin type, device mask

**Additional File**:
A file a Track needs alongside its main data to render, such as samples or ROM data.
_Avoid_: dependency, resource

**Picture**:
Embedded artwork bytes attached to a Track or detected in data.
_Avoid_: cover art, image (when meaning the engine payload)

**Engine Sample Format**:
Stereophonic signed 16-bit sample data produced by a Renderer; the only rendering output
format.
_Avoid_: PCM, audio buffer

**Spectrum Snapshot**:
1–96 log-spaced FFT levels (0..100) from the last 2,048-frame window completed in a PCM
batch. `analyze` returns levels without a frame offset.

**Detection**:
The engine operation that enumerates Tracks and Pictures in data. Scanner may stop
opening directory or playlist entries between native Detection calls.
_Avoid_: scan (for engine detection), indexing

**Exact Load**:
Opening a concrete Location without Detection. The returned Module is owned by the caller.
