# ZXTune Android Context Map

As-is model: each context records its current responsibilities, seams and, where retained,
open questions; target architecture is out of scope.

## Model principles

- Contexts are logical domains defined by language and ownership, not Gradle modules,
  packages or processes.
- The external C++ engine is modelled by the Native Engine Gateway's consumer-side Engine
  Boundary Contract, including PCM counts and the position and loop marker at the start
  of the native chunk. Partial pulls within a chunk report the same anchor. On request,
  `analyze` returns the last spectrum snapshot from the PCM just returned; Playback
  associates it with that batch's end.
- Cross-process contracts are Ports, documented in the publishing context.

## Contexts

| Context | Responsibility |
| --- | --- |
| [Native Engine Gateway](./contexts/native-engine-gateway/CONTEXT.md) | Loads the C++ engine and adapts Track, Renderer (including priming and spectrum capture), Properties, synchronized Engine Options, Detection, Plugin and Picture contracts. |
| [VFS & Browsing](./contexts/vfs-and-browsing/CONTEXT.md) | Owns the virtual file tree: roots, archive overlay and index, content cache, VFS Port and browsing. |
| [Remote Catalogs](./contexts/remote-catalogs/CONTEXT.md) | Owns per-source remote metadata models, cached catalogs, fetch/refresh and TTL. |
| [Playlist](./contexts/playlist/CONTEXT.md) | Owns the durable ordered Playlist, Playlist Port, Saved Playlist export/parsing and statistics. |
| [Playback](./contexts/playback/CONTEXT.md) | Orders commands and output settlements. The Playback Session owns queue streams, the unloaded pending navigation target, and the current Playback and its Source Token. Its fixed PCM source feeds the Transport, which resolves position and retained spectrum at the playback head and watches for timeline transitions, including while waiting for PCM and at final drain. |
| [Media & OS Integration](./contexts/media-and-os-integration/CONTEXT.md) | Owns MediaSession, media buttons, notifications, widget, audio focus, noisy-audio and persistent storage capability. |
| [UI Shell](./contexts/ui-shell/CONTEXT.md) | Owns activities, pages, presentation models, selection, navigation and presentation state, including active-task Browser progress. |
| [Cover Art](./contexts/cover-art/CONTEXT.md) | Owns Picture storage, image resolution, cover selection and the Cover Art Port; consumers own bitmap caches. |
| [Preferences & Settings](./contexts/preferences-and-settings/CONTEXT.md) | Owns the typed preference store, Port, settings catalogue and Engine Options bridge. |
| [Telemetry](./contexts/telemetry/CONTEXT.md) | Owns telemetry events, traces, URL encoding, dispatch and the in-memory offline buffer. |
| [System Services](./contexts/system-services/CONTEXT.md) | Owns Import Orchestration, ringtone creation, sharing/sending, the Plugins Port and permission brokering. |

## Relationships

Arrows point consumer→provider, not data-flow. Solid is an in-process call or Port
consumption; dashed is a Telemetry event. Port owner and backing context are in the Ports
table.

```mermaid
flowchart LR
  UI["UI Shell"] --> VFS["VFS & Browsing"]
  UI --> PLA["Playlist"]
  UI --> MOS["Media & OS Integration"]
  UI --> PRE["Preferences & Settings"]
  UI --> CA["Cover Art"]
  UI --> SS["System Services"]
  MOS --> PB["Playback"]
  MOS --> PRE
  MOS --> CA
  MOS --> VFS
  MOS --> SS
  PB --> NG["Native Engine Gateway"]
  PB --> PLA
  PB --> VFS
  PB --> PRE
  VFS --> NG
  VFS --> RC["Remote Catalogs"]
  VFS --> PLA
  RC --> VFS
  VFS --> CA
  PLA --> NG
  PLA --> VFS
  SS --> PLA
  SS --> VFS
  SS --> NG
  SS --> MOS
  SS --> PB
  CA --> NG
  CA --> VFS
  PRE --> NG
  UI -.-> TE["Telemetry"]
  VFS -.-> TE
  PB -.-> TE
  SS -.-> TE
  MOS -.-> TE
```

Telemetry is available to all contexts; the graph shows primary emitters.
MediaSession projects the playback track's title, author and duration, including Playlist overrides.
It also projects Playback's accepted Shuffle and Repeat modes to the UI. Repeat commands go
to Playback's Track Loop control, not the renderer property write path.
Playback owns Position Holds and Rebases. The Media Model pairs state and metadata by Playback
ID on the current controller. UI Shell uses that pair to display position and stops sending seeks
when a drag becomes observably stale; release resets the thumb to the latest projection.
The outgoing MediaSession seek carries only a timestamp.
UI Shell polls the Visualizer Port. Playback uses those polls to renew capture demand and
serves only spectrum reached by the measured output head.
Tracker uses the Playback ID from MediaSession state to select next-block renderer samples.

## Process overlay

Contexts are logical; this is where each runs today.

| Process | Contexts present |
| --- | --- |
| main | UI Shell; System Services (zero-UI activities); client-side stubs for VFS & Browsing, Playlist, Cover Art, Preferences & Settings and Media & OS Integration; Telemetry client |
| `:service` | Playback; VFS & Browsing; Remote Catalogs; Playlist; Cover Art; Preferences & Settings; Native Engine Gateway; System Services (jobs and Plugins Port); Media & OS Integration (server side); Telemetry (client) |
| `:analytics` | Telemetry (client and internal provider) |

Defined by `apps/zxtune-android/zxtune/src/main/AndroidManifest.xml`.

## Shared technical infrastructure

Not contexts:

- `io`, `net`, `utils` and `Log` are platform utilities.
- `fs/http` is owned by Remote Catalogs; VFS & Browsing reuses it for content downloads.
- `fs/dbhelpers` is shared by VFS & Browsing (content download), Remote Catalogs
  (metadata caching), Playlist and Cover Art (DB statistics and transaction helpers);
  policy ownership is split and tracked as a seam.

## Ports

| Port | Owner | Backing context | Contract | Notes |
| --- | --- | --- | --- | --- |
| VFS Port | VFS & Browsing | VFS & Browsing | `content://${applicationId}.vfs`; target-first resolve and listing (also result-only), distinct empty results and error rows, client-scoped progress, app-only Search Sessions | `:service`, non-exported, `grantUriPermissions` |
| Playlist Port | Playlist | Playlist | `content://${applicationId}.playlist` | `:service`, non-exported |
| Preferences Port | Preferences & Settings | Preferences & Settings | `content://${applicationId}.preferences` | `:service`, non-exported; get/list/put/delete and per-key notifications |
| Cover Art Port | Cover Art | Cover Art | `content://${applicationId}.coverart` | `:service`, exported without permission |
| Plugins Port | System Services | Native Engine Gateway | `content://${applicationId}.plugins` | `:service`, non-exported; lossy display catalog |
| Analytics Port | Telemetry | Telemetry | `content://${applicationId}.analytics.internal` | `:analytics`, non-exported; `push` only |
| Media Browser Service | Media & OS Integration | Playback | `MediaBrowserServiceCompat` | exported but package-restricted |
| Visualizer Port | Media & OS Integration | Playback | AIDL `IVisualizer`; void `getSpectrum` fills gaps with zeros; Tracker exposes state and pattern text | binder in MediaSession extras |

Playback's Playlist Queue reads ordered snapshots and observes changes to refresh Shuffle.
The File Queue uses the VFS Port for sibling discovery, saved playlists and folder listing
changes. The Feed Queue uses it for draws and keeps unique references in playback order.
The Browser and Search Queue attach independently to the same Search Session. The Browser sends
the selected hit's occurrence through app-owned `playFromUri` extras; the item URI stays canonical.
Passive resolutions do not populate the cache used by Browser resolves that can index archives.
The Playback Session opens unloaded queue references through Native Engine Gateway, without
Detection for exact Playlist row locations. Resolution and opening share a process-wide
load slot, including across service recreation.
Ringtone creation opens the current Track's exact Location through Native Engine Gateway
without a Playback Queue.

## Simplification candidates

Cross-context candidates needing coordinated changes (each context also lists its own):

- Typed Engine boundary models and full metadata (Native Engine Gateway, Playlist,
  Playback, UI Shell).
- Cache and shared-infrastructure ownership (VFS & Browsing, Remote Catalogs, Cover Art,
  Preferences & Settings).
- Import, Saved Playlist and Feed ownership (Playlist, VFS & Browsing, Remote Catalogs,
  System Services).
- Media and UI projection ownership (Media & OS Integration, Playback, UI Shell).
- Preference and Telemetry hardening (Preferences & Settings, Telemetry).
