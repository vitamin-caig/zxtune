# Media & OS Integration

Owns the app's operating-system boundary: the Media Browser Service, MediaSession, media
buttons, notifications, widget, audio focus, noisy-audio handling and device capabilities
such as Persistent Storage. Projects the Playback Session outward and OS controls back in.

Paths are relative to `apps/zxtune-android/zxtune/src/main/java/app/zxtune/`.

## Responsibilities

Owns the Media Browser Service, MediaSession and OS control translation, playback
projection, status notification, widget, audio focus, Persistent Storage, permission and
power helpers, Media Model and Visualizer Port, detailed below.

Not responsibilities: authoritative playback state (Playback), Track library (Playlist),
content (VFS), cover-art storage (Cover Art), UI presentation (UI Shell).

## Model

### Service shell

- The service is a `MediaBrowserServiceCompat` in `:service` and the composition root. It
  loads the Engine asynchronously, creates the Playback Session and MediaSession, connects
  the status notification and widget, restores the last session, and bridges Engine
  Options from preferences (`MainService.kt`). Teardown cancels service work and releases
  registered resources in reverse order, including Playback after its consumers.
- Only the app's own package may obtain the root; child loading reports an error
  (`MainService.kt`).
- Removing the task stops playback and the service. Media button intents are forwarded to
  the media-button receiver (`MainService.kt`).

### MediaSession projection and control

- The session is created with media buttons, transport controls and an unsupported queue
  flag enabled. A control callback, media-button receiver, session activity and the
  Visualizer binder in extras are installed (`device/media/MediaSessionControl.java`).
- The control callback maps play, pause, stop, previous, next, seek, custom add actions,
  current-parameter commands, shuffle and repeat to Playback operations
  (`device/media/ControlCallback.kt`).
- Browser search playback uses `playFromUri` with the canonical item URI and optional app-owned
  Search Selection extras: directory, submitted text, session ID and hit offset. Ordinary play
  requests omit them and keep their existing route (`device/media/SearchSelectionExtras.kt`).
- `seekTo` carries only a timestamp. Playback captures the current token on receipt; if the
  occurrence changes before then, an already-sent seek can affect the new item.
- Pause maps to stop; there is no pause state (`device/media/ControlCallback.kt`).
- The status publisher shows queued errors as toasts and projects Playback snapshots into state and
  metadata: title, artist, comment, program, strings, channel names, duration, size, media
  URI, id and playback ID. It resolves the share URL and cover-art media URIs and preloads
  lockscreen art for SDK 29 and below (`device/media/StatusPublisher.kt`).
- Playback snapshot equality and state extras include Playback ID, Timeline and whether
  position advances. A Position Hold publishes speed zero without changing play state. A
  Timeline change refreshes the clock even at the same offset; metadata and its enrichment
  are scoped by Playback ID, not Timeline.
- MediaSession uses a `Long` Playback ID and an `Int` Timeline on the wire. Parameter
  commands and the seek projection decode Playback IDs only in the active ID range.
- MediaSession uses the playback track's title, author and duration, including values from a
  Playlist row. Empty title and author are omitted from the corresponding module attributes;
  display fallbacks do not restore the module's title or author.
- Navigation Mode maps to MediaSession Shuffle Mode; Track Loop maps to Repeat Mode
  (`device/media/Utils.kt`). The status publisher projects the modes accepted by Playback,
  including updates after startup loading. The control callback forwards standard setters
  and app toggle actions to Playback.

### Notifications and widget

- The status notification is a media-style foreground notification. It mirrors play
  state, rebuilds actions and starts or stops foreground mode. Its pause action is a stop
  action (`device/ui/StatusNotification.kt`).
- The home-screen widget mirrors play state and metadata and uses media-button pending
  intents for previous, play/pause and next (`device/ui/WidgetHandler.kt`).
- Notification channels (`services`, `events`) and event notifications are owned here
  (`device/ui/Notifications.kt`).

### Audio policy

- Audio focus requests gain on play, stops playback on loss and transient loss, and
  resumes on gain. Ducking is not handled (`device/media/AudioFocusConnection.kt`).
- Playback stops when the audio output becomes noisy
  (`device/media/NoisyAudioConnection.kt`).

### UI-facing model

- The Media Model is the activity-scoped client model. It connects to the Media Browser
  Service and exposes controller, playback state, metadata, shuffle and repeat modes,
  Visualizer and cover-art flows.
  A Seek Projection pairs state and metadata from the current controller by Playback ID.
  It reports the held position or current clock position immediately, then ticks once per second
  only while advancing. Without a matching ID there is no pair; without Timeline or advance
  data a matched pair stays static. The model refreshes both inputs on compat session readiness and
  unregisters callbacks when their controller is retired (`device/media/MediaModel.kt`).
- It owns a two-entry cover-art bitmap cache and publishes analytics for image loads
  (`device/media/MediaModel.kt`).

### Visualizer Port

- The Visualizer binder is published in MediaSession extras
  (`device/media/MediaSessionControl.java`).
- `IVisualizer.getSpectrum` is the AIDL contract
  (`apps/zxtune-android/zxtune/src/main/aidl/app/zxtune/rpc/IVisualizer.aidl`). Playback selects
  the spectrum at the measured head. Retrieval returns void and fills the requested array,
  zeroing gaps and any unused tail. The same port exposes Tracking State and on-demand
  Pattern Presentation addressed by the signed 32-bit Playback Generation and pattern.
  The generation is the same active Playback ID that MediaSession publishes as a `Long`.
  Results exceeding 64 Ki UTF-16 code units are unavailable. Binder failures propagate to
  the polling client (`rpc/VisualizerProxy.kt`).

### Device capabilities

- Persistent Storage resolves the user-selected `ZXTune` directory through SAF or legacy
  storage and persists the location under `persistent_storage`
  (`device/PersistentStorage.kt`).
- The permission helper handles persistable URI permissions and system-settings writes
  (`device/Permission.kt`).
- Power management exposes doze and battery-optimization state and a fix-it intent
  (`device/PowerManagement.kt`).

## Entities

DDD-lite: no independent playback aggregate; it projects the Playback Session.

- Aggregate root: none of its own; **Playback Session** is the source of truth.
- Entity: **Status Notification**, **Widget**, **Media Model** (client-side).
- Value objects: **Playback Projection** (state and metadata), **Audio Focus State**,
  **Persistent Storage Location**.
- Operations, not aggregates: Publish, Control, Restore, Request Focus, Persist Location.

## Owned state

- Durable: `persistent_storage` preference; notification channels are OS state.
- Ephemeral: MediaSession state and metadata projection, status notification, widget,
  audio focus.
- Not owned here: Playback state and position (Playback), cover art (Cover Art), Playlist
  files (Playlist and Persistent Storage), Engine Options (Preferences and Engine
  Gateway).

## Invariants

- The Playback Session is authoritative; MediaSession is a projection.
- The MediaSession queue flag is enabled but no queue behavior exists.
- The status notification mirrors play state; scan progress has a separate notification.
- Session restore is delegated to Playback and installed only if still valid.
- Visualizer data comes from Playback; this context only transports it.

## Ports

- **Media Browser Service**: the service shell, exported but package-restricted.
- **Visualizer Port**: AIDL `IVisualizer`, binder in MediaSession extras.
- **Media Buttons**: exported media-button receiver.
- **Widget**: exported app widget provider.

## Code map

- `MainService` — service shell and composition root.
- `device/media/` — session control, control callback and status publisher, audio focus,
  noisy-audio connection, Media Model, utilities.
- `device/ui/` — status notification, widget, notifications.
- `device/` — Persistent Storage, permission, power management.
- `rpc/` and `src/main/aidl/` — Visualizer Port.

## Seams and simplification candidates

| # | Candidate | Impact | Effort | Risk |
| --- | --- | --- | --- | --- |
| 1 | Make pause and ducking first-class or remove pause/queue affordances. | High | Medium | Medium |
| 2 | Split composition root from OS adapter inside the service shell. | High | Medium | Medium |
| 3 | Unify status notification and widget control construction. | Medium | Low | Low |
| 4 | Remove duplicate bitmap caches and metadata logic between Media Model and status publisher. | Medium | Medium | Low |
| 5 | Fix Navigation Mode to MediaSession Shuffle Mode mapping. | Medium | Low | Low |
| 6 | Make MediaSession a pure projection with no control state. | Medium | Medium | Low |
| 7 | Decide whether the Visualizer Port should be its own context; publication stays here. | Medium | Medium | Low |
| 8 | Centralize exported-component security policy. | Medium | Low | Medium |
| 9 | Unify and make audio focus policy configurable; document ducking. | Medium | Low | Low |
| 10 | Move Persistent Storage to its own context or explicitly keep it here. | Medium | Medium | Medium |
| 11 | Unify Media Model client state and position with authoritative Playback. | Medium | Medium | Low |
| 12 | Remove SDK-29-only lockscreen art special cases. | Low | Low | Low |

## Related contexts

- Playback — authoritative Playback Session.
- Cover Art — artwork and icons.
- Playlist — Saved Playlists and Persistent Storage consumers.
- Preferences & Settings — preferences and Engine Options bridge.
- UI Shell — Media Model consumer and control presentation.
- System Services — separate notifications and foreground services.

## Glossary

See `GLOSSARY.md`.
