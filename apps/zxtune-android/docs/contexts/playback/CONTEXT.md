# Playback

Owns the Playback Session: the active Sequence of Playable Items, the Renderer and
Transport, navigation mode, seek and visualization. It is the authority for playback
state; Media & OS Integration projects it outward.

Paths are relative to `apps/zxtune-android/zxtune/src/main/java/app/zxtune/`.

## Responsibilities

Owns the Playback Session (Queue, Sequence, Playback, Playable Item, Renderer, PCM source,
Visualizer), Transport, Track Loop, Navigation Mode, Playback Position, Visualizer data,
last-session restore and service-shell exposure, detailed below.

Not responsibilities: MediaSession, notifications, widgets, audio focus and OS policy
(Media & OS Integration); VFS, Playlist storage, Track detection, cover-art storage.

## Model

### Playback Session

- `ServiceLocal` owns the `Session` and Transport. Its Main mailbox orders commands,
  settlements and publication; workers handle queue, renderer and output work.
- `Session` owns one accepted Queue and the current `Playback`. The Transport borrows
  one fixed `PcmSource` adapter from the session. The adapter serializes pulls, including when
  a pull waits for the next item. The Source Token holds the sequence ID. A manual selection
  starts a new Sequence; automatic advance replaces its Playback without changing the sequence ID.
  `Playback` owns one activated `PlayableItem` lifetime (id,
  accepted reference, item, detached snapshot, renderer, loop, terminal outcome and
  cursor/position); the factory assigns `Playback.Id`, which the session packs into the Source Token. The Queue only
  provides and orders the item stream. The service publishes the latest whole
  `PlaybackService.snapshots` value (playback ID, timeline, item, state, position and whether
  it advances). `PlaybackService.modes` starts with default Track Loop and Navigation Mode,
  then reflects accepted commands and merges saved values for modes the user has not changed.
  The service resolves toggle commands against its current mode in mailbox order.
  Each queued `PlaybackService.errors` event goes to at
  most one collector; clients do not receive callbacks
  (`playback/service/Session.kt`, `playback/service/Playback.kt`, `playback/PlaybackService.kt`).
  Slices and internal snapshots carry an opaque Source Token. Pulls check token sequence ID and
  permission for the calling Output Run; seek checks playback ID. Property reads and writes require the active
  announced Renderer and take a typed Playback ID. Reads update the query Bundle in
  place: `String`, `Long` and `Int` defaults select the reply types; unsupported entries stay
  untouched. The reply carries the playback ID. Writes use the MediaSession property conversion via
  `RawPropertiesAdapter`: booleans and numeric strings become numbers; unsupported values
  and setter failures are logged per key. A successful write acknowledges the request even
  if some properties could not be applied. Writes ignore `zxtune.sound.looped`; Track Loop
  changes go through playback controls.
  Pull takes a frame-aligned `PcmBuffer.Slice` in interleaved shorts and returns a view of the
  written prefix, end, failure or supersession. The session and renderer use `Frequency` in Hz
  and typed sample and frame counts; `playback/RendererBoundary.kt` adapts them to the native
  renderer calls.
- `RendererSession` wraps a single Engine Renderer. The session primes it before initial playback
  or candidate adoption; a stopped restore seeks without priming. Priming is a zero-size
  render that can stage PCM without consuming it or advancing the reported position or loop marker.
  The session owns the retry cache (`preloaded`) for PCM rejected after a real pull. A changed
  loop marker advances the timeline when the first part of its PCM batch is accepted
  (`playback/service/RendererSession.kt`,
  `playback/service/Session.kt`).
- Playback state stays `PLAYING` through the final audio drain and becomes `STOPPED` on
  settlement. Snapshot emissions expose item, transport and seek-landing changes.
- Each manual Next or Previous opens a new one-way channel. Commands resolve their first
  reference in order, even if an earlier reference is delayed. A newer command starts from
  the pending reference and supersedes its load; only the latest channel may advance the
  pending target after a failed candidate. At a clean boundary the last reachable target
  remains pending. Reversing to the current occurrence does not restart playback.
- The session is authoritative for the current item. It requests and opens one `ItemRef` at
  a time. Moves use the accepted reference, which may preserve a repeated entry's position.
  Publication and restore use the loaded item's ID, which detection may have changed
  (`playback/service/Session.kt`).

### Playable Item

- `Item` carries a public id, data id (Engine Location), title, author, program, comment,
  strings, duration and size (`playback/Item.kt`).
- `PlayableItem` adds playable capabilities and `Releaseable`
  (`playback/PlayableItem.kt`); it owns exactly one Engine Module internally and hides
  the Module type. Consumers use its properties and `createPlayer`; `Item` is metadata
  only.
- For files, `id` and `dataId` are the same Location; for Playlists, `id` is the Playlist
  Track URI and `dataId` the underlying Location
  (`playback/service/PlaylistQueue.kt`, `playback/service/ItemLoader.kt`).

### Ownership and release

- Callers release Playable Items, not Modules.
- Playback queues and sessions share one process-wide I/O slot for reference resolution
  and opening items, including across service recreation.
  Cancellation can detach the caller, but does not free the slot until physical
  work returns. The session releases any item that arrives after cancellation.
- `select(uri)`, `forward(after)` and `backward(before)` return `Result<ItemsChannel>`.
  `nextItem` returns an unloaded reference without receiving playback feedback.
  `null` marks a clean end; a resolution failure closes the stream with a cause.
  The session opens a fresh stream for automatic advance and releases each stream when done.
  Release abandons the stream without waiting for its physical I/O (`playback/service/Queue.kt`).
- `Session` releases the accepted Queue once and contains analytics failures; `Playback`
  releases its Playable Item and Renderer once. Rejected candidates are retired without
  being announced, and the detached `Item` in `PlaybackSnapshot` stays valid after release
  (`playback/service/Session.kt`, `playback/service/Playback.kt`, `playback/Item.kt`).
- Playback IDs wrap from `0xfffff` to 1; zero means no playback. Each Playback lifetime
  has at most one announced Renderer, which is never replaced.
  A failed render keeps it; reselect the item to recover. Only an unannounced first Renderer
  may be dropped.
- `PlayerImpl` owns the output target and render/write workers but borrows `PcmSource`.
  The service closes the Transport before releasing the session and finishing its final save.
  Shutdown does not join abandoned item opens. A replacement waits for the previous final
  save before restoring, writing preferences or allocating audio output. The service holds Spectrum
  Demand for the current Output Run; the Renderer Session owns capture continuity and the
  Transport owns Retained Spectrum.

### Queue Traversal and Navigation Mode

- The queue-lifetime `QueueSource` opens initial, forward and backward traversals from an explicit
  boundary. It yields references without opening Modules. A burst of pending commands shares
  one queue-owned order captured on first demand. Each channel owns its own cursor; Queue
  and Queue Source keep no committed cursor (`playback/service/Queue.kt`).
- Direct selection reports the chosen track's failure without trying a sibling. Next and
  Previous skip failed loads and renderer initialization failures within one stream.
- The session opens candidates through `ItemLoader` before probing the Renderer, without
  holding the I/O slot during the probe. Direct selection of a raw file keeps the first
  detected Module without reopening it.
- `QueueFactory` routes Playlist rows to a Playlist Source and resolves other selections through
  VFS on first demand. A bare feed starts with empty history; a saved playlist keeps its file
  order and repeated positions. Both select the first playable entry. Selecting or restoring a
  track offers only that track. If its parent cannot be resolved, `FileQueue` contains only the
  selected track.
- `FileQueue` follows folder, archive sibling and saved-playlist order. Archive siblings take
  precedence over feed ancestry. Missing anchors end traversal. Navigation skips directories
  and multitrack containers.
- `SearchQueue` routes Search Selections before sibling discovery. It owns its own VFS attachment
  and traverses ordered hit occurrences, including duplicates, while skipping containers. A stale
  handoff plays the selected URI without waiting for search completion, and navigation anchors to
  the first matching URI in the replacement session, never the old offset or physical siblings.
  At a running tail, manual Next makes no move; automatic advance can wait up to 750 ms for more
  hits outside queue serialization and the shared load slot. A later traversal can see new hits.
  The timeout does not wait for an unresponsive observer or page read to return.
  Search order is independent of Shuffle; Search Sessions are not persisted on playback restore.
- `FeedQueue` uses the nearest feed ancestor and seeds history with the exact selection
  when there is one. It discards repeat IDs before offering them for loading. Five
  consecutive duplicates stop new draws without an error; existing history remains navigable.
  Each forward channel examines at most five entries, including filtered entries.
  This limit is separate from duplicate-draw exhaustion and does not apply to backward channels.
- Bare feeds draw on demand during selection. Later draws and successor loads happen on demand
  during navigation or automatic advance.
- Folder Shuffle uses the same shuffled view as Playlist Shuffle. A folder listing is read
  on first use and again on the next move after a VFS listing-change notification. Existing
  traversals keep their order. A directory-unavailable result keeps the previous view and is retried
  on the next move; an empty listing removes all members. No provider response is an I/O failure.
  An unavailable saved playlist directory yields an empty queue. Feeds and saved playlists keep their
  own order. There is no filesystem watcher or automatic Browser listing refresh.
- `PlaylistSource` takes one ordered snapshot per fresh Ordered or Looped navigation.
  Shuffle uses a view created on the first move after entering Shuffle. Playlist edits refresh
  the view on fresh navigation: removals keep survivor order and their former positions as anchors;
  additions reshuffle all live rows without changing the currently playing track.
  Each channel reads the next row before loading it, using the burst's captured order.
  Manual navigation rechecks the row around the output handoff.
  Mode changes do not cancel a traversal already in progress.
  Each row loads its stored track Location exactly, without detecting descendants.
  The loader uses Playlist metadata for title, author and duration and the live module
  for program, comment, strings and size (`playback/service/PlaylistQueue.kt`,
  `playback/service/ItemLoader.kt`).
- Playlist, file, feed and search sources share the `Queue` stream and cancellation lifecycle
  (`playback/service/Queue.kt`, `playback/service/QueueFactory.kt`).
- **Navigation Mode** is `Ordered`, `Looped` or `Shuffle` (code: `SequenceMode`),
  persisted as `playlist.navigation_mode` (`playback/PlaybackControl.kt`,
  `playback/service/SessionStorage.kt`); Shuffle also applies to finite folder and archive listings.
- **Track Loop** is the per-Track repeat setting (code: `TrackMode.LOOPED`), persisted as
  `zxtune.sound.looped` and passed to the Engine (`playback/PlaybackControl.kt`,
  `playback/service/ServiceLocal.kt`).

### Transport and audio output

- The fixed-source transport contracts are `Player` and `PcmTarget`
  (`playback/service/Player.kt`, `sound/PcmTarget.kt`). Output uses the fixed PCM source rate,
  chosen from the hardware rate when the session starts. Individual write attempts borrow a
  `PcmBuffer.Slice`, return the accepted `SamplesCount` and throw on output errors. The target
  allocates a zero-filled `PcmBuffer` sized to its effective
  capacity for final-drain padding. Run-relative output positions use `FrameIndex(Long)`.
  The writer owns target stop.
- The `Player` contract starts, stops, and closes output. An accepted run returns one
  settlement with a frozen audible position and an optional failure. After Stop, Play resumes
  from that position; after natural end, Play rewinds. A failed output target is replaced on
  a later Play. A playback head that stalls during the final drain is an output failure.
  The session handles automatic advance without interrupting the output run.
- The Transport keeps detached submitted PCM range metadata for the effective sink capacity plus one
  maximum write. It resolves the Playback Head for the matching Output Run, Playback ID and
  Timeline without waiting for a write. The head can prove a prefix of an in-flight write;
  an unavailable head falls back to the accepted real end, and an evicted head does not resolve.
  A Transition Watch can sample the head while the writer waits for PCM if it retains a matching
  range. It reports one match, not periodic progress. The Transport adds no latency compensation.
  Padding is unmapped in live reads. At final drain, a head in accepted tail padding proves the
  exact end of real PCM for both the watch and settlement.
- Audio output is S16 stereo through `AudioTrack`, with the native rate capped at 48 kHz
  and 160 ms preferred latency. The adapter anchors the unsigned 32-bit head counter at
  each start and treats any mid-run decrease as rollover, not as a new baseline
  (`device/sound/SoundOutputPcmTarget.kt`, `sound/PlaybackHeadUnwrapper.kt`).
- The Transport opens and closes the system audio-effect session for the output session
  (`device/sound/SoundOutputPcmTarget.kt`).

### Seek and visualization

- `SeekControl` exposes Track duration and Playback Position (`playback/SeekControl.kt`).
  The service holds the latest requested seek position until it is applied or dropped.
  A stopped seek changes the next start without starting output. Stop drops an unapplied
  request but preserves an applied landing. Playback rejects a seek if the captured Playback ID
  no longer matches when processed; a Timeline change alone does not invalidate it. The
  MediaSession command carries only a timestamp, so an occurrence change before capture can
  still redirect it.
- The Source Snapshot carries the Timeline start independently of the render cursor, so it
  survives conflation. The service holds that start for a new Timeline until the active
  Output Run reports a matching Playback Head observation. It publishes one Position Rebase
  and permits interpolation; each new Timeline supersedes the old watch. A callback already
  queued for the owner cannot rebase after Stop or supersession (`playback/service/ServiceLocal.kt`).
- A nonempty Visualizer read renews Spectrum Demand for 150 ms of monotonic time, even on a
  miss. It runs no FFT. The render worker checks the live Output Run and current Source Token
  once per native batch. Automatic advance keeps the run's lease; stop, seek halt and close
  end it. Only with demand does the renderer session call `analyze` on the PCM just returned by
  `render`, before rendering the next batch. A hidden client stops polling; its last request can
  still authorize capture until the lease expires.
  The service reads retained spectrum only on a Visualizer request. It never analyzes already
  queued PCM.
- A PCM slice carries at most one detached snapshot, eligible at the end of its render batch,
  or covered PCM with no snapshot yet. The batch end can lag the FFT window end by up to one
  render batch. Uncaptured PCM
  and analysis failures leave gaps. Seek, replay, loop and a new run or renderer start a new
  Capture Segment; changing bands or renewing without skipping PCM does not. Same-run cached
  PCM keeps the snapshot only in the portion containing its batch end, rebased to that portion.
  A replacement run can replay cached PCM, but cannot use its old snapshot or analyze it again.
  Without a seek or PCM gap, the native FFT window can continue across a run change.
- For a measured head `H > 0`, the Transport finds accepted real frame `H - 1`. It returns up
  to 96 levels from the newest snapshot whose batch end is at or before `H` in that range's exact
  Source Token and Capture Segment. A snapshot is not eligible until its entire batch is accepted
  and played. One predecessor can survive eviction for a range that still
  needs it. The outgoing track can supply spectrum after render-ahead advances to the next track.
  Before the first frame, on a missing or failed head, or for padding, pending PCM, gaps or
  evicted ranges, public retrieval fills the array with zeros. Unused tail entries are also
  zeroed. Position keeps its separate fallback.
- The accepted-frame lookup does not depend on spectrum. A future tracker start anchor belongs
  to `[start, end)` and is eligible only after its anchored frame is accepted and consumed, unlike
  a spectrum batch end. That head-aligned payload is not implemented. The Visualizer Port's
  Tracker reads the installed renderer's next-block state and pattern text from the Playable
  Item. It uses the Playback ID as the generation and rejects results after replacement.

### Session restore

- The Playback Session persists `last_played_path` and `last_played_position` together
  from the same occurrence. A requested Position Hold is not saved; a confirmed landing,
  head-backed rebase or settlement is. At clean natural end, the displayed position stays at
  the end but the saved position is zero, including when release handles the final settlement
  (`playback/service/ServiceLocal.kt`).
- Restore opens a Queue while there is no selected or pending item. A newer selection can
  supersede it while it waits.
- An explicit Track Loop or Navigation Mode command takes precedence over startup loading
  of the corresponding saved setting (`playback/service/SessionStorage.kt`).

## Entities

DDD-lite: only lifecycle-bearing objects are aggregates.

- Aggregate root: **Playback Session** — accepted Queue, current Playback and PCM adapter.
- Entity: **Playback** — one activated Playable Item lifetime. Owns its `Playback.Id` from
  construction, item, detached snapshot, Renderer handle, Track Loop state, terminal outcome
  and cursor/position.
- Entity: **Playable Item** — a Track plus its internally owned Engine Module, identified
  by public id and data Location; `Releaseable`, Module hidden.
- Entity: **Transport** — the render/output loop and its state machine.
- Value objects: Playback Position, Track Loop, Navigation Mode, Playback State.
- Operations, not aggregates: Activate, Navigate, Seek, Restore.

## Owned state

- Durable: `last_played_path` and `last_played_position` in Preferences only.
- In-process: current and pending Queues, active traversal, Source Token, current Playback
  and its accepted reference, Renderer, Transport state, Visualizer.
- Not owned here: Track library (Playlist), MediaSession and OS state (Media & OS), cover
  art, Engine Options.

## Invariants

- The Playback Session is the authority for playback state; MediaSession is a projection.
- Queue provisions and orders unloaded references; the Playback Session opens the items and
  owns the accepted Queue and current Playback.
- A manual selection starts a new Sequence; automatic advance keeps it and replaces its
  Playback.
- Playback owns one selected Renderer; a candidate Playback is prepared before it can
  replace the active one.
- A Playable Item's data Location identifies the Track; the public id identifies the
  playback source (Playlist Track URI or file Location).
- Track Loop and Navigation Mode are independent.
- A failed initial renderer probe does not install that candidate. Navigation keeps the previous
  item when no playable successor is found. Queue and Queue Source keep no committed cursor.
- The current Track and Order Index are not stored in the Playlist.
- A manual transition settles the old run and discards queued output before committing.
- Clients pass Source Tokens back unchanged. The session validates what each operation needs.
- The writer checks run permission before each write. The owner revokes intake before session
  teardown. A saved audible position is used only for its playback ID and timeline.
- Renderer rewind is a position seek to zero, not a separate restart operation.

## Ports

Playback owns no IPC port. Media & OS Integration publishes the Media Browser Service and
Visualizer Port on its behalf; Playback also exposes an in-process service interface.

## Code map

- `playback/` — service-facing contracts, item types and helpers shared with other features.
- `playback/service/` — ServiceLocal, Session, Playback, queues and item loading;
  SessionStorage, PlayerTransport, Player, SourceToken, RendererSession and PcmSource.
- `playback/stubs/` — null-object items and visualizer.
- `sound/` — Transport and sample source/target contracts.
- `device/sound/` — AudioTrack output adapter.

## Seams and simplification candidates

| # | Candidate | Impact | Effort | Risk |
| --- | --- | --- | --- | --- |
| 1 | Make pause a first-class Transport/session state or document stop-only playback everywhere. | High | Medium | Medium |
| 2 | Expose queue navigation to Media & OS if system queue commands are needed. | High | Medium | Medium |
| 3 | Persist the current Playable Item and Order Index, or keep the explicit split. | Medium | Medium | Medium |
| 5 | Surface Transport errors to UI instead of logging them only. | Medium | Low | Low |
| 6 | Replace sample-count progress with Engine renderer state. | Medium | Medium | Low |
| 7 | Separate the Playback Session from command coalescing. | Medium | Medium | Low |
| 8 | Define a stable Visualizer Port contract and ABI; keep publication in Media & OS Integration. | Medium | Medium | Low |
| 9 | Define shuffle previous semantics explicitly. | Low | Low | Low |
| 11 | Unify Playable Item identity and Engine Location in one type. | Medium | Medium | Medium |
| 12 | Defer holder release until the transport acknowledges source retirement. | High | Medium | Medium |

## Open questions

- Should pause be first-class?
- Should the Queue expose a system-facing navigation contract?
- Should the current item and Order Index be persisted?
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
