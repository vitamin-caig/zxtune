# Playback

The Playback Session: active Sequence, Renderer, Transport, seek and visualization.

## Language

**Playback Session**:
Owns the accepted Queue, active Sequence and playback state, including the unloaded pending
target of manual navigation. Provides a fixed PCM adapter for the Transport to borrow.
_Avoid_: player, playback service (when meaning the aggregate)

**Playable Item**:
A Track plus its internally owned Engine Module and playback metadata, ready to render.
For a Playlist row, the data Location is the row's stored Location.
`Releaseable`; the caller releases the item, never its hidden Module.
_Avoid_: item, track (bare), song, module

**Item Reference** (`ItemRef`):
An unloaded queue entry with a queue ID and Engine Location. The session keeps the accepted
reference for navigation and uses the loaded Playable Item's ID for publication and restore.

**Sequence**:
One user-initiated or restored playback stream identified by the Sequence ID in the Source
Token. Manual selection starts a new one; automatic advance replaces the current Playback
without changing the Sequence ID.
_Avoid_: queue, playlist, playback

**Playback**:
One activated Playable Item lifetime. Owns its `Playback.Id` from construction, the item,
detached snapshot, Renderer handle, applied Track Loop state, terminal outcome and
cursor/position.
_Avoid_: sequence, queue, playback session

**Renderer**:
The Engine per-track renderer created from a Playable Item and owned by a Renderer Session.
_Avoid_: player, engine player, core player

**Samples Source**:
A non-owning adapter pulling PCM from the current Renderer.
_Avoid_: source (bare), sample provider

**Renderer Session**:
One Engine Renderer with position, properties, priming and rendering, owned by Playback.

**Property Bundle**:
A map of renderer properties. Reads update the query in place using typed defaults. Both
reads and writes use the MediaSession conversion rules. Writes cannot change Track Loop.

**PCM Source**:
The Playback Session's transport-facing port. Its adapter serializes pulls into caller-owned
PCM and returns a slice, end, failure or supersession.
_Avoid_: samples source, renderer, queue

**Source Token**:
An opaque value issued by the Playback Session and passed back unchanged for token-based operations.
It packs sequence ID, playback ID and timeline. Sequence ID changes on manual install.

**Sequence ID**:
An opaque identity for a user-initiated playback sequence. A manual selection generates
one; automatic advance reuses it. Old sequences' pulls are rejected.
_Avoid_: authority, chain id

**Playback ID**:
An opaque identity assigned to each Playback, even for a repeated URI; zero means no
selection. The Playback Session packs it into the token and property writes are scoped to it. Discard
cached Property Bundles when it changes.
_Avoid_: item id, index

**Timeline**:
The PCM generation that changes on seek, replay and acceptance of PCM with a changed loop
marker. Its start stays fixed even as the renderer advances. Public snapshot equality includes
the Timeline and Playback ID, so a new generation can publish at the same position.
_Avoid_: epoch, version

**Queue Source**:
The queue-lifetime provider of item order and traversal cursors. A source owns its history
or listing state, not the currently playing item.

**Queue**:
Owns a file, feed, search or Playlist source and exposes cancellable `select`, `forward` and `backward`
item streams. It manages their shared I/O lifecycle and keeps no accepted cursor.
_Avoid_: playlist, sample queue

**File Queue** (`FileQueue`):
Orders folder and archive siblings or saved playlist entries, including repeated entries in a
saved playlist. An unavailable folder keeps the previous listing for this move; the next move retries.

**Feed Queue** (`FeedQueue`):
Draws unique references from a VFS feed and keeps their order for navigation. Five consecutive
duplicates stop new draws without discarding history.

**Search Queue** (`SearchQueue`):
Navigates ordered occurrences in a VFS Search Session through its own attachment, skipping containers.

**Items Channel**:
A releasable, single-consumer stream of Item References in one direction. Each move opens a
fresh channel. `nextItem` requests one reference; `null` marks a clean end. A resolution
failure closes the stream with a cause.

**Candidate Occurrence**:
A position in the queue's captured order, including a particular occurrence of a repeated
entry in a saved playlist. Manual navigation can target it before opening a Module.
_Avoid_: queue, flow, candidate iterator

**Transport**:
The render and writer workers pulling from the PCM Source and writing to Audio Output.
_Avoid_: player, sound player, engine

**Load Slot**:
The process-wide exclusive slot for Playback reference resolution and item opening. An
abandoned load keeps the slot until its physical operation returns.

**Output Run**:
One accepted start of the fixed-source Transport through cleanup. Its settlement carries the
optional failure and the last available audible position for that run. Stop versus clean end is
known by the service owner from its command and terminal state.

**Playback Position**:
The current Track offset, anchored to the Playback Head or held at an explicit position.
_Avoid_: position (unqualified), time, offset

**Position Hold**:
A non-advancing Playback Position: the latest seek request or the start of a Timeline
waiting for its first matching Playback Head observation.

**Position Rebase**:
The one-shot update that replaces a Position Hold with a matching head-backed clock anchor.

**Transition Watch**:
A replaceable request for the first Playback Head observation matching an Output Run, Playback
ID and Timeline. It can check while the writer waits for PCM and retains a matching range.
During final drain, a head in accepted tail padding can match the exact end of real PCM.

**Playback State**:
Stopped or Playing. Playing includes the final audio drain.
_Avoid_: status, mode

**Track Loop**:
The setting that repeats the current Track according to the Engine's loop information.
Playback publishes it with Navigation Mode after startup loading and accepted commands.
_Avoid_: looped, track mode, repeat

**Navigation Mode**:
Ordered, Looped or Shuffle. A pending burst uses one captured order across its channels.
Shuffle also applies to finite folder and archive listings and reuses a view until membership
or mode changes at the next fresh navigation.
_Avoid_: sequence mode, shuffle mode, repeat mode

**Audio Output**:
The sample sink writing stereophonic signed 16-bit data to the device. The real-time port
returns each write's accepted `SamplesCount`, exposes frames consumed since the Output Run
started and allocates caller-owned PCM buffers sized to the sink capacity.
_Avoid_: target, backend, output device

**Frame Count**:
A size or distance in stereo PCM frames, one sample per channel per frame (`FramesCount(Int)`).

**Frame Index**:
A position in stereo PCM frames relative to the start of an Output Run (`FrameIndex(Long)`).

**Playback Head**:
The Audio Output's count of consumed frames in the current Output Run. The Transport maps it
to submitted real PCM, not to the Renderer cursor. Known tail padding proves the exact real
end only for settlement and the final-drain watch.

**PCM Slice**:
A `PcmBuffer.Slice` is a frame-aligned range in a borrowed buffer. `SampleOffset` and
`SamplesCount` are in interleaved shorts; two shorts make one stereo frame.

**Visualizer**:
A provider that requests capture and reads Retained Spectrum for the active Output Run.
_Avoid_: analyzer, spectrum view

**Spectrum Demand**:
A 150 ms lease for the render worker to capture up to 96 bands. A nonempty Visualizer read
renews it for the current Output Run, even if the read returns no spectrum.

**Capture Segment**:
A stretch of contiguous analyzed PCM in an Output Run and Timeline. It can include frames
before its first snapshot; a gap cannot borrow snapshots from an earlier segment.

**Retained Spectrum**:
Detached snapshots selected for the last consumed real frame at the measured Playback Head.
The snapshot's render batch end must be reached and accepted in the same Capture Segment and
Source Token.
