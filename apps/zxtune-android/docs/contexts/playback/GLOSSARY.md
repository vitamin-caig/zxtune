# Playback

The Playback Session: current sequence, Renderer, Transport, seek and visualization.

## Language

**Playback Generation**:
32-bit token assigned by the Visualizer when a Holder is installed. Clients scope pattern caches to the
Visualizer connection and generation; seeks and loops do not change the generation.

**Playback Session**:
The service-side aggregate owning the current Iterator, Playable Item, Renderer and
Transport.
_Avoid_: player, playback service (when meaning the aggregate)

**Playable Item**:
A Track plus its internally owned Engine Module and playback metadata, ready to render.
`Releaseable`; releasing it releases the Module, whose type is not exposed.
_Avoid_: item, track (bare), song, module

**Renderer**:
The Engine per-track renderer created from a Playable Item; the current Holder owns it,
while Samples Source and Visualizer only borrow it.
_Avoid_: player, engine player, core player

**Samples Source**:
A non-owning adapter pulling PCM from the current Renderer.
_Avoid_: source (bare), sample provider

**Iterator**:
A sequence of Playable Items supporting current, next and previous.
_Avoid_: playlist (for non-playlist sequences), queue

**Transport**:
The loop pulling samples from a Renderer, exchanging buffers and writing to Audio Output.
_Avoid_: player, sound player, engine

**Playback Position**:
The current time offset in the current Track.
_Avoid_: position (unqualified), time, offset

**Playback State**:
Stopped, Playing or the transient Seeking state.
_Avoid_: status, mode

**Track Loop**:
The setting that repeats the current Track according to the Engine's loop information.
_Avoid_: looped, track mode, repeat

**Navigation Mode**:
The Ordered, Looped or Shuffle behaviour of Playlist iteration.
_Avoid_: sequence mode, shuffle mode, repeat mode

**Audio Output**:
The sample sink writing stereophonic signed 16-bit data to the device.
_Avoid_: target, backend, output device

**Visualizer**:
The session-owned provider that fills spectrum buffers and exposes Tracking State and Pattern
Presentation for the current Holder.
_Avoid_: analyzer, spectrum view
