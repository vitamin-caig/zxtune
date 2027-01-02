# Media & OS Integration

The operating-system boundary projecting the Playback Session and routing OS controls
back into it.

## Language

**Playback Projection**:
The OS-facing view of Playback state, position, metadata and accepted modes.
The playback track supplies title, author and duration, including Playlist overrides.
_Avoid_: playback state (for the projection), session state

**Media Session**:
The OS session object carrying the Playback Projection and receiving transport controls.
_Avoid_: playback session, player, controller

**Search Selection**:
Optional `playFromUri` extras carrying a Search Session occurrence alongside the canonical play URI.

**Media Browser Service**:
The Android service publishing the Media Session and accepting media clients.
_Avoid_: media service, player service

**Media Model**:
The UI client-side model of the Media Session.
_Avoid_: player model, controller, view model

**Seek Projection**:
Track duration and position from state and metadata with the same Playback ID on the
current controller. It ticks locally only from an advancing clock anchor.
This pairing does not add an occurrence ID to the timestamp-only `seekTo` command.

**Status Notification**:
The media-style foreground notification mirroring Playback state.
_Avoid_: playback notification, player notification

**Widget**:
The home-screen remote control for Playback.
_Avoid_: app widget, remote views

**Audio Focus**:
The OS policy arbitrating shared audio output between apps.
_Avoid_: focus, audio policy

**Media Button**:
A hardware or software transport input delivered through the OS.
_Avoid_: key, control

**Visualizer Port**:
The cross-process AIDL contract for played spectrum, Tracker state and pattern text.
The void spectrum call fills the output array (zeros for gaps at the head); Tracker
identifies the playback occurrence by its signed 32-bit generation.
_Avoid_: visualizer service, analyzer

**Persistent Storage**:
The user-selected storage directory for durable app files, including Saved Playlists.
_Avoid_: external storage, ZXTune directory
