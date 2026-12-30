# Formats Contract

`src/formats` defines per-family decoder contracts that turn raw bytes into typed
containers. Concrete decoders live in the family directories; registration and detection
policy live in `src/core`.

## Common shape

Every decoder exposes a short description, a non-empty `Binary::Format` matcher, and
decodes a `Binary::Container`; a null result means unrecognized. Chiptune, archived, image,
and multitrack decoders return subcontainers of the input; packed decoders consume an input
prefix and return unpacked data. Family types expose `T::Ptr`.

## Chiptune

- `Container`: `Binary::Container` plus `Checksum` and `FixedChecksum`.
- `Decoder`: description, format, fast `Check`, `Decode`.
- `decoders.h` lists tracker, AY/YM, digital, FM, SAA, emulation, and music-file decoders.
- `PatchedDataBuilder` applies patched-data transformations; common helpers create
  containers with known or calculated CRCs.
- Digital Studio's `ChannelBuilder::SetEnd` and ChipTracker's `ChannelBuilder::SetStop`
  report encoded terminators on the row where they occur. Players retain them for pattern
  presentation, not as playback commands.

## Archived

- `Container`: `Binary::Container` plus `ExploreFiles`, `FindFile`, and `CountFiles`.
- `File`: name (may contain path separators), size, data.
- `Decoder`: description, format, `Decode` (no `Check`).
- Walk order is preserved; files may expose directory-like names.

## Packed

- `Container`: `Binary::Container` plus `PackedSize` (always > 0).
- `Decoder`: description, format, `Decode`; decoding uses exactly the first `PackedSize`
  bytes.
- `packed/decoders.h` covers compressors, packed screens, disk images, and compiled
  executable formats.

## Image

- `Container`: `Binary::Container` plus `OriginalSize` (always > 0).
- `Decoder`: description, format, `Decode`.
- Image decoders are separate from chiptune music-file decoders; see `image/decoders.h`.

## Multitrack

- `Container`: `Chiptune::Container` plus `TracksCount` and 0-based `StartTrackIndex`.
- `Decoder`: description, format, fast `Check`, `Decode`.
- `multitrack/decoders.h` covers indivisible-track formats such as SID, NSF, GBS, SAP, KSS,
  and HES.
- HES uses a supplied catalog bound over the decoded bytes as its track count.
  Bounds of 1–256 are valid; a missing or invalid bound falls back to 32.
  The bound is not a song count. A bound of one opens raw track zero at the
  root; otherwise the decoder preserves the header start index.

## Invariants

- Decoders never mutate their input.
- Chiptune and multitrack decoders provide a fast `Check`; archived, packed, and image
  decoders rely on `Decode`.
- Family metadata (checksums, packed/original sizes, track counts) is part of the contract.
- Decoders do not register themselves; `src/core/plugins` owns registration and detection.

Related: `../binary/CONTRACT.md`, `../analysis/CONTRACT.md`, `../core/CONTRACT.md`,
`../module/CONTRACT.md`. Out of scope: decoder implementations, format grammars, core
plugin taxonomy/registration, and rendering.
