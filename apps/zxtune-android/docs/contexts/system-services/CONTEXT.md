# System Services

Owns the app's zero-UI, OS-facing actions: Import Orchestration, Ringtone creation,
sharing/sending, plugin enumeration and the permission/external-action broker, triggered
by UI, media controls or OS requests. Background jobs, providers and the Plugins Port run
in `:service`; the zero-UI `SharingActivity` and `ResultActivity` run in the main
process. Owns no durable domain state.

Paths are relative to `apps/zxtune-android/zxtune/src/main/java/app/zxtune/`.

## Responsibilities

Owns Import Orchestration, Ringtone creation, sharing/sending, plugin enumeration and the
Plugins Port, the zero-UI permission/external-action broker and Media & OS progress
notifications, detailed below.

Not responsibilities: UI presentation (UI Shell), Playlist storage and order (Playlist),
VFS browsing (VFS & Browsing), Track detection/rendering (Native Engine Gateway),
Playback Session state (Playback), MediaSession/notification policy (Media & OS
Integration), event transport (Telemetry).

## Model

### Import Orchestration

- `ScanService` is a non-exported `IntentService` in `:service`
  (`ScanService.java`, `src/main/AndroidManifest.xml`).
- `add(context, uris)` starts an Import Job; `add(context, Item)` inserts one Playlist
  Track directly and notifies (`ScanService.java`).
- Import Orchestration recursively expands directories and playlist reference files
  (`.xspf`, `.ayl`) through `Scanner.analyzeIdentifier` (`core/Scanner.java`,
  `ScanService.java`).
- Every detected module is inserted immediately, duplicates included; there is no staging,
  deduplication or rollback (`ScanService.java`).
- Progress is a foreground notification refreshed every two seconds under a partial wake
  lock (`ScanService.java`).
- Cancel stops scanning and the service; inserted tracks remain (`ScanService.java`).
- Import Orchestration is a System Services side effect, not a Playlist responsibility.

### Ringtone

- `RingtoneService` is a non-exported `LifecycleService` in `:service`
  (`RingtoneService.kt`, `src/main/AndroidManifest.xml`).
- A Ringtone Job takes the current Track's engine Location and a duration in seconds
  (`RingtoneService.kt`).
- It opens that exact Track, including its Subpath, and does not browse siblings, expand
  containers or playlists, or draw from feeds (`RingtoneLoader.kt`).
- It renders at the WAV target rate, looped, for the requested duration, and zero-fills
  a short render before writing (`RingtoneService.kt`).
- Output is `<moduleId>_<seconds>.wav` under the public Ringtones directory; module id is
  the CRC property or a URI hash (`RingtoneService.kt`).
- MediaStore is queried and updated or inserted by data path; the row is set as the actual
  default ringtone and an event notification is sent (`RingtoneService.kt`).
- Failures are logged and shown as toasts; partial files or MediaStore rows are not
  cleaned up (`RingtoneService.kt`).

### Sharing and sending

- `SharingActivity` is a non-exported, transparent, zero-UI activity
  (`SharingActivity.kt`, `src/main/AndroidManifest.xml`).
- **Share** builds `text/plain` with the VFS share URL. **Send** builds `application/octet`
  with a VFS file URI, subject, text, stream and read-permission grant
  (`SharingActivity.kt`).
- Send requires a media URI and a module size; it resolves the content URI through the VFS
  Port (`SharingActivity.kt`).
- The activity launches the system picker, then starts the chosen target, granting URI read
  permission and inferring the social action from the intent
  (`SharingActivity.kt`).
- Sharing does not use the current Playback Item; it reconstructs requests from
  MediaMetadata and VFS capabilities.

### Plugins

- `PluginsProvider` is a non-exported content provider in `:service`
  (`PluginsProvider.java`, `src/main/AndroidManifest.xml`).
- A query returns a matrix cursor of `Type` and `Description` for every engine plugin
  (`PluginsProvider.java`).
- Player plugins collapse from a device capability bitmask into one display type by fixed
  precedence; container plugins map to archive/compressor/decompiler/multitrack, others
  fall back to Unknown (`PluginsProvider.java`).
- The catalog is a display projection only, not the full engine capability model.
- Enumeration uses blocking `Api.instance()` (`PluginsProvider.java`).

### Permission and external-action broker

- `ResultActivity` is a non-exported, zero-UI activity
  (`ResultActivity.kt`, `src/main/AndroidManifest.xml`).
- It brokers storage permission, persistent-storage location, power-management setup,
  runtime permissions and the notification-permission gate before Import Orchestration
  (`ResultActivity.kt`).
- It owns no state beyond the in-flight activity result; each action finishes after the
  system result.

## Entities

DDD-lite: no durable aggregate.

- Aggregate root: none.
- Entity: **Import Job**, **Ringtone Job** — service-scoped operations with progress and
  cancellation.
- Value objects: **Import Request**, **Ringtone Request**, **Share Request**, **Send
  Request**, **Plugin Descriptor**, **External Action Request**.
- Components, not aggregates: **Plugins Port**, **Permission Broker**.
- Operations, not aggregates: Import Orchestration, Create Ringtone, Share, Send,
  Enumerate Plugins, Request Permission.

## Owned state

- Durable: none. Ringtone files and MediaStore rows are OS-owned; Playlist Tracks are
  owned by Playlist.
- In-memory: active Import Job, active Ringtone Job and its accepted item, the current
  share/send request and the plugin cursor.
- Not owned here: Playlist database, VFS tree, Engine Modules directly,
  MediaSession, notification channels, telemetry buffer.

## Invariants

- All System Services components are local-only and non-exported.
- Import Orchestration appends Playlist Tracks; it does not create a second library or a
  batch transaction.
- Import Orchestration progress is a separate notification from the playback status
  notification.
- No job survives process death; there is no durable job queue.
- A Ringtone Job releases its Playable Item even if cancellation prevents conversion from starting.

## Ports

- **Plugins Port**: `content://${applicationId}.plugins`, owner System Services,
  backing contract Native Engine Gateway, process `:service`, non-exported. Query returns
  plugin type and description rows.
- No Port for Import Orchestration, Ringtone or Sharing; they are internal service/activity
  entry points.
- Consumes the **Playlist Port**, **VFS Port**, **Media & OS Integration** notifications,
  and **Native Engine Gateway** detection, exact loading and rendering.

## Code map

- `ScanService.java` — Import Job.
- `RingtoneService.kt` — Ringtone Job.
- `SharingActivity.kt` — Share/Send flow.
- `PluginsProvider.java` — Plugins Port and plugin projection.
- `ResultActivity.kt` — permission/external-action broker.
- `core/Scanner.java` — recursive detection and playlist-file expansion.
- `RingtoneLoader.kt` — scoped loading for Ringtone conversion.
- `device/ui/Notifications.kt` — progress and event notifications.
- `src/main/AndroidManifest.xml` — zero-UI activities, services and providers.

## Seams and simplification candidates

| # | Candidate | Impact | Effort | Risk |
| --- | --- | --- | --- | --- |
| 1 | Give Import Orchestration a first-class job model: request, progress, cancel, result, deduplication. | High | High | Medium |
| 2 | Move Import Orchestration to Playlist or a dedicated context. | Medium | Medium | Medium |
| 4 | Publish the full plugin capability model, not a lossy display enum. | Medium | Low | Low |
| 5 | Split `ResultActivity`'s broker into feature-owned scoped contracts. | Medium | Low | Medium |
| 6 | Unify sharing, sending and ringtone metadata instead of reading MediaMetadata and Playback items differently. | Medium | Medium | Low |
| 7 | Make import duplicates explicit or deduplicate by Location. | Medium | Low | Medium |
| 8 | Make Ringtone creation idempotent and clean up failures. | Medium | Low | Low |
| 9 | Move Ringtone output to scoped storage. | Medium | Medium | Medium |
| 10 | Make plugin enumeration asynchronous, removing blocking `Api.instance()`. | Medium | Low | Low |
| 11 | Unify import and Ringtone notifications with Media & OS notification policy. | Low | Low | Low |
| 12 | Use a durable work/job mechanism if jobs must survive process death. | High | High | Medium |

## Open questions

- Should Import Orchestration be a Playlist capability or its own context?
- Should Import Orchestration deduplicate or preserve duplicates?
- Should Import Orchestration be transactional or resumable?
- Should Ringtone reuse Playback or a dedicated render use case?
- Should sharing use the current Playback Item instead of MediaMetadata?
- Should the Plugins Port expose full capabilities?
- Should `ResultActivity` be split by permission/action domain?
- Should these jobs survive process death?
- Should Ringtone output use scoped storage?

## Related contexts

- Playlist — Import Orchestration target and Playlist Track ownership.
- VFS & Browsing — Locations, playlist files and content URIs.
- Native Engine Gateway — detection, rendering and plugin enumeration.
- Playback — shares the `PlayableItem` capability, not playback state or navigation.
- Media & OS Integration — notifications and persistent-storage actions.
- UI Shell — launches Import Orchestration, Ringtone, Share/Send and permission requests.
- Telemetry — import, ringtone and social events.
- Cover Art — not involved; no direct dependency.

## Glossary

See `GLOSSARY.md`.
