# Binary Contract

`src/binary` provides immutable byte containers, non-owning views, format matchers, and
stream adapters used by decoders and the engine.

## Data and views

- `Data`: immutable byte range with a non-null, stable start and a size.
- `View`: non-owning pointer/size with `SubView` and typed `As<T>`; zero length normalizes
  the pointer to null.
- `Dump`: owning, move-only byte vector.

## Containers

- `Container`: `Data` plus `GetSubcontainer`; subcontainers stay valid after the parent is
  destroyed.
- `BaseContainer`: CRTP delegate helper.
- Factories copy, take, share, or wrap data.

## Formats

- `Format::Match` checks only a candidate at the current start; pattern formats check the
  declared pattern at its pattern offset, and composite scanning formats check a header
  and footer window. It never searches forward.
- `ScanningFormat::NextMatchOffset` searches later candidates and returns the input size
  when none match. Plain scanners therefore return 0 for empty input; composite scanners
  require non-empty input.
- Factories build pattern, scanning, composite, and match-only formats.

## Streams

- `DataInputStream`: sequential typed/byte/string reads, `Peek`/`Skip`/`Seek`, and
  `Require` on underflow.
- `InputStream`: container reads through `GetSubcontainer` (read, rest, already-read).
- `OutputStream`/`SeekableOutputStream`: view receivers; seekable adds position and seek.

## Invariants

- Views never own memory; the referenced data outlives them. Containers are immutable and
  subcontainers isolate lifetime from the parent.
- `Match` checks only the current start; `NextMatchOffset` searches later candidates and
  uses the input size as the no-match sentinel.
- Decoder outputs follow `src/formats/CONTRACT.md`.

Related: `../analysis/CONTRACT.md`, `../formats/CONTRACT.md`. Out of scope: concrete
grammars and decoders, compression, base64, dumps, and serialization.
