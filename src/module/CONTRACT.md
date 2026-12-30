# Module Contract

`src/module` defines an opened module, its immutable metadata/properties, its stateful
renderer, and the render pipeline (loop, gain, fade, silence). Player and format
implementations plug in here.

## Holder

`Holder` is immutable: it exposes module information, read-only properties, and
`CreateRenderer(samplerate, params)`. Renderers are independent per playback instance.

## Information and state

- `Information`: `Duration` and `LoopDuration` as `Time::Milliseconds`, plus an optional
  `Track` layout (`ChannelsCount`, `PositionsCount`, `LoopPosition`).
- `Renderer`: `GetState`, `Render` (empty chunk = end), `Reset`, and `SetPosition`;
  out-of-range seeks are safe and only flush. `GetState` reports the state at which the
  next non-empty `Render` block starts. `SetPosition` must not depend on prior looping:
  seeking to the beginning restores the initial state.
- `State`: `At`, `LoopCount`, and optional track state (position, pattern, line, tempo,
  quirk, active channels).
- `Renderer::Ptr` is mutable and must not be shared between concurrent render loops.

## Track presentation

Discover [`TrackPresentation`](track_presentation.h) by casting the holder, not by checking
`Information::Track` or live `State::Track`. `GetPattern(index)` returns display text on demand:
one line per row, newline-separated with no trailing newline. An invalid index or unavailable
pattern returns an empty string. Keep the holder alive while requesting text. Implementations
must allow concurrent requests, including during playback. Use live `State::Track` to select
the pattern and highlight its current row.

## Additional files

`AdditionalFiles` is an optional holder extension: `Enumerate` lists unresolved relative
names, and `Resolve` supplies data. Resolution lives in `src/core/additional_files_resolve.h`.

## Attributes

Keys are in `src/module/attributes.h`:
- Display: `Type`, `Title`, `Author`, `Program`, `Computer`, `Date`, `Comment`, `Version`,
  `Strings`, `Platform`, `Picture`.
- Contract: `ChannelsNames` (newline-delimited; only when `zxtune.core.channels_mask` is
  supported) and `SupportedParameters` (newline-delimited ids).
- Storage: `CRC`, `FixedCRC`, `Size`, `Container`, `Subpath`, `Extension`, `Filename`,
  `Path`, `Fullpath`.
- Runtime: `CurPosition`, `CurPattern`, `CurLine`.

`Container` is a `>`-delimited plugin chain. Missing attributes are absent, not empty
strings.

## Loop and pipeline

- `LoopParameters`: loop count 0 is always allowed; otherwise looping must be enabled and
  either the limit is 0 (unlimited) or the count is within it.
- `CreatePipelinedRenderer` wraps a holder renderer with loop control, gain, fade-in/out,
  and silence detection. Typed lookups prefer holder properties, then supplied parameters
  (player-local over process-global). Sample rate comes from parameters or the explicit
  overload.
- `FrameDurationParameter` tracks `zxtune.core.frameduration`.

## Factories

`Factory`, `ExternalParsingFactory`, and `MultitrackFactory` create holders from binary,
chiptune, or multitrack containers with initial properties, bridging `src/formats` to
`Holder`.

HES finds the catalog row by CRC32 of the decoded bytes, then uses the selected
raw ID to look up the duration. A catalog length
sets both holder duration and the renderer's playback window. Missing lengths
retain the normal GME timing fallback. Each source declares its selector
bound through the length of its positional timing list, including untimed slots.

## Invariants

- Holder metadata and properties are read-only after creation.
- Renderer state is the only mutable playback state; `Render` returns an empty chunk
  exactly when no more data is produced.
- Channel names do not define channel count unless the channels mask parameter is
  supported.
- Storage and supported-parameter attributes are semantic; other attributes are
  descriptive.

Related: `../core/CONTRACT.md`, `../sound/CONTRACT.md`, `../parameters/CONTRACT.md`,
`../formats/CONTRACT.md`. Out of scope: concrete players and device emulation, external
codecs, format containers, and audio output.
