# Playback

Owns the Playback Session: the current sequence of Playable Items, the Renderer and
Transport, navigation mode, seek and visualization. It is the authority for playback
state; Media & OS Integration projects it outward.

Paths are relative to `apps/zxtune-android/zxtune/src/main/java/app/zxtune/`.

## Responsibilities

Owns the Playback Session (Iterator, Playable Item, Renderer, Samples Source,
Visualizer), Transport, Track Loop, Navigation Mode, Playback Position, Visualizer data,
last-session restore and service-shell exposure, detailed below.

Not responsibilities: MediaSession, notifications, widgets, audio focus and OS policy
(Media & OS Integration); VFS, Playlist storage, Track detection, cover-art storage.

## Model

### Playback Session

- `PlaybackServiceLocal` implements the aggregate, owning an `Iterator`, a current `Holder`,
  an `AsyncPlayer` Transport and one Visualizer (`playback/service/PlaybackServiceLocal.kt`).
- `Holder` owns the Playable Item, Engine Renderer and Samples Source
  (`playback/service/PlaybackServiceLocal.kt`); releasing it releases Renderer
  and Track and emits the play analytics event.
- Playback state derives from the Transport: `PLAYING` when started, otherwise `STOPPED`
  (`playback/service/PlaybackServiceLocal.kt`). `SEEKING` is transient, emitted by
  Transport events (`playback/service/PlaybackEvents.kt`).
- Commands run on a cached, non-serialized thread pool. Activation coalesces the latest
  URI; navigation coalesces next/prev deltas
  (`playback/service/PlaybackServiceLocal.kt`).

### Playable Item

- `Item` carries a public id, data id (Engine Location), title, author, program, comment,
  strings, duration and size (`playback/Item.kt`).
- `PlayableItem` adds playable capabilities and `Releaseable`
  (`playback/PlayableItem.kt`); it owns exactly one Engine Module internally and hides
  the Module type. Consumers use its properties and `createPlayer`; `Item` is metadata
  only.
- For files, `id` and `dataId` are the same Location; for Playlists, `id` is the Playlist
  Track URI and `dataId` the underlying Location
  (`playback/PlaylistIterator.java`, `playback/AsyncScanner.java`).

### Ownership and release

- Callers release Playable Items, not Modules; releasing an item releases its Module.
  `Module` stays a Native Engine Gateway concept, outside the Playback API.
- `Iterator` owns prefetched Playable Items; `getItem()` transfers the current item to the
  Playback Session, and the iterator releases discarded items (evicted history, a replaced
  current item) (`playback/FileIterator.java`, `playback/PlaylistIterator.java`).
- `Holder` owns the current Playable Item and its Engine Renderer
  (`playback/service/PlaybackServiceLocal.kt`). Module and Renderer have independent
  lifetimes and release independently; `SeekableSamplesSource` and `PlaybackVisualizer`
  are non-owning views over the Renderer, never releasing it.
- `AsyncPlayer` owns the samples target and its threads but borrows the current
  `SamplesSource`; it never releases the source or Renderer
  (`sound/AsyncPlayer.java`).
- `PlaybackServiceLocal` owns the Iterator, Holder, AsyncPlayer, callbacks and executor;
  it stops the transport before releasing the holder
  (`playback/service/PlaybackServiceLocal.kt`).
- Replacing the holder releases the old one immediately
  (`playback/service/PlaybackServiceLocal.kt`); the transport may still read the old
  source, so deferred release is a known seam.

### Iterators and Navigation Mode

- `Iterator` exposes the current Playable Item and next/prev operations
  (`playback/Iterator.kt`).
- `FileIterator` walks VFS files, scans asynchronously, keeps a one-slot queue, supports
  feeds and reopens items on demand; history is bounded by 128 MB
  (`playback/FileIterator.java`).
- `PlaylistIterator` navigates the Playlist by Order Index, using Playlist metadata for
  title, author and duration and the live module for program, comment, strings and size
  (`playback/PlaylistIterator.java`).
- `IteratorFactory` selects Playlist or File iteration from the URI
  (`playback/IteratorFactory.java`).
- **Navigation Mode** is `Ordered`, `Looped` or `Shuffle` (code: `SequenceMode`),
  persisted as `playlist.navigation_mode` (`playback/PlaybackControl.kt`,
  `playback/IteratorFactory.java`); it affects playlist iteration only.
- **Track Loop** is the per-Track repeat setting (code: `TrackMode.LOOPED`), persisted as
  `zxtune.sound.looped` and passed to the Engine (`playback/PlaybackControl.kt`,
  `playback/service/PlaybackServiceLocal.kt`).

### Transport and audio output

- `AsyncPlayer` owns a Player Thread and a Consume Sound Thread, with explicit states from
  uninitialized through started, stopping and released (`sound/AsyncPlayer.java`).
- The Transport pulls PCM buffers from a `SamplesSource`, exchanges buffers with
  the consumer through a one-second exchanger timer and writes to the `SamplesTarget`
  (`sound/AsyncPlayer.java`, `sound/AsyncSamplesTarget.java`). The source fills each buffer
  through the legacy full-buffer adapter; a short fill is end of stream for the source.
- Seek requests are applied between buffers and produce the transient seeking state
  (`sound/AsyncPlayer.java`).
- End of stream triggers `onFinish`, requesting the next Playable Item; the Transport waits
  up to five seconds for a replacement source (`playback/service/PlaybackEvents.kt`,
  `sound/AsyncPlayer.java`).
- `SeekableSamplesSource` requires a full buffer fill; a short fill rewinds the Engine
  Renderer to zero through `position = TimeStamp.EMPTY` and returns `false`
  (`playback/service/SeekableSamplesSource.kt`).
- Audio output is S16 stereo through `AudioTrack`, with the native rate capped at 48 kHz
  and 160 ms preferred latency (`sound/SamplesSource.kt`,
  `device/sound/SoundOutputSamplesTarget.kt`).
- The Transport opens and closes the system audio-effect session for the output session
  (`device/sound/SoundOutputSamplesTarget.kt`).

### Seek and visualization

- `SeekControl` exposes Track duration and Playback Position (`playback/SeekControl.kt`);
  Position is the Transport position (`playback/service/PlaybackServiceLocal.kt`).
- `Visualizer` fills the caller's buffer with logarithmic spectrum levels and exposes optional Tracking State
  and Pattern Presentation (`playback/Visualizer.kt`). `PlaybackVisualizer` reads state from
  the renderer and text through the Playable Item.
- On Holder installation the session supplies a new source to `PlaybackVisualizer`, which assigns
  its Playback Generation. Shutdown clears the source before releasing the Holder. Check generation
  before fetching pattern text and discard visualizer results if the source changed during a read.
  The JNI lookup retains the module during formatting or returns null if already released.

### Session restore

- The Playback Session persists `last_played_path` and `last_played_position`
  (`playback/service/PlaybackServiceLocal.kt`).
- Restore runs on a separate thread and installs the restored holder only if the iterator
  is still the stub.

## Entities

DDD-lite: only lifecycle-bearing objects are aggregates.

- Aggregate root: **Playback Session** — current Iterator, Holder and Transport.
- Entity: **Playable Item** — a Track plus its Engine Module, identified by public id and
  data Location.
- Entity: **Transport** — the render/output loop and its state machine.
- Value objects: Playback Position, Track Loop, Navigation Mode, Playback State.
- Operations, not aggregates: Activate, Navigate, Seek, Restore.

## Owned state

- Durable: `last_played_path` and `last_played_position` in Preferences only.
- In-process: current Iterator, current Holder, Transport state, Visualizer.
- Not owned here: Track library (Playlist), MediaSession and OS state (Media & OS), cover
  art, Engine Options.

## Invariants

- The Playback Session is the authority for playback state; MediaSession is a projection.
- One current Holder and one Renderer exist at a time; the Renderer is single-owner.
- A Playable Item's data Location identifies the Track; the public id identifies the
  playback source (Playlist Track URI or file Location).
- Track Loop and Navigation Mode are independent.
- The current Track and Order Index are not stored in the Playlist.
- The Transport state machine owns start/stop; seek is applied between buffers.
- Renderer rewind is a position seek to zero, not a separate restart operation.

## Ports

Playback owns no IPC port. Media & OS Integration publishes the Media Browser Service and
Visualizer Port on its behalf; Playback also exposes an in-process service interface.

## Code map

- `playback/` — Item, PlayableItem, Iterator, PlaybackControl, SeekControl, Visualizer,
  Callback, iterators and scanner.
- `playback/service/` — PlaybackServiceLocal, PlaybackEvents, samples source, visualizer.
- `playback/stubs/` — null-object iterators, items and visualizer.
- `sound/` — Transport and sample source/target contracts.
- `device/sound/` — AudioTrack output adapter.

## Seams and simplification candidates

| # | Candidate | Impact | Effort | Risk |
| --- | --- | --- | --- | --- |
| 1 | Make pause a first-class Transport/session state or document stop-only playback everywhere. | High | Medium | Medium |
| 2 | Add a first-class queue if Media & OS queue commands are to be supported. | High | Medium | Medium |
| 3 | Persist the current Playable Item and Order Index, or keep the explicit split. | Medium | Medium | Medium |
| 4 | Apply Navigation Mode to File iteration or document it as playlist-only. | Medium | Low | Low |
| 5 | Surface Transport errors to UI instead of logging them only. | Medium | Low | Low |
| 6 | Replace sample-count progress with Engine renderer state. | Medium | Medium | Low |
| 7 | Separate the Playback Session from command coalescing/executor implementation. | Medium | Medium | Low |
| 8 | Define a stable Visualizer Port contract and ABI; keep publication in Media & OS Integration. | Medium | Medium | Low |
| 9 | Define shuffle previous semantics explicitly. | Low | Low | Low |
| 10 | Expose the 128 MB File iterator budget as policy. | Low | Low | Low |
| 11 | Unify Playable Item identity and Engine Location in one type. | Medium | Medium | Medium |
| 12 | Defer holder release until the transport acknowledges source retirement. | High | Medium | Medium |

## Open questions

- Should pause be first-class?
- Should a queue be first-class?
- Should the current item and Order Index be persisted?
- Should Navigation Mode apply to file playback?
- Should Transport errors reach the user?
- Should progress follow Engine state rather than rendered samples?
- When can the service release the previous holder after a source change?
- Should the Visualizer Port remain published by Media & OS Integration or move to its own context?

## Related contexts

- Playlist — supplies Playlist Tracks and Order Index.
- VFS & Browsing — supplies files and feeds for File iteration.
- Native Engine Gateway — Renderers, Track metadata and Locations.
- Media & OS Integration — MediaSession, controls, audio focus and notifications.
- Preferences & Settings — last played location and position.
- UI Shell — now-playing and control presentation.

## Glossary

See `GLOSSARY.md`.
