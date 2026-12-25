# Glossary Map

Eleven logical bounded contexts, each owning its language in
`docs/contexts/<context>/GLOSSARY.md`. This map only locates them and records main
relationships; contexts are not packages or processes.

## Contexts

- [Native Engine Gateway](./docs/contexts/native-engine-gateway/GLOSSARY.md): adapts the
  C++ engine to app-facing Track, Renderer (including priming, Rendered Loop, per-batch Spectrum Snapshot),
  Properties, synchronized Engine Options, Exact Load, Detection and Plugin contracts.
- [VFS & Browsing](./docs/contexts/vfs-and-browsing/GLOSSARY.md): virtual file tree,
   roots, archive overlay/index, content cache, VFS Port, full and browser resolve,
    result-only resolve and listing, client-scoped progress, directory-unavailable errors,
     app-only Search Sessions, and listing-change observers (publishing TODO).
   Passive resolves do not populate the resolved-object cache.
- [Remote Catalogs](./docs/contexts/remote-catalogs/GLOSSARY.md): per-source remote
  metadata, cached catalogs, fetch/refresh.
- [Playlist](./docs/contexts/playlist/GLOSSARY.md): durable ordered Playlist, Playlist
  Port, Saved Playlist files.
- [Playback](./docs/contexts/playback/GLOSSARY.md): Playback Session and fixed-source Transport,
    File, Feed, Search and Playlist Queues, iteration, Navigation Mode, Sequence, Playback, Renderer Session,
    Item Reference, Items Channel, Candidate Occurrence, PCM Source, Source Token, Property Bundle, Output Run, Audio Output,
  PCM Slice, Frame Count, Frame Index, Playback Head, Timeline, Position Hold, Position Rebase
   and Transition Watch through final drain; Spectrum Demand, Capture Segment and Retained Spectrum.
    The Load Slot is shared across service instances. Track Loop is set through playback
    controls, not a Property Bundle.
- [Media & OS Integration](./docs/contexts/media-and-os-integration/GLOSSARY.md):
   MediaSession, Search Selection, Playback and Seek Projections, Visualizer Port (Spectrum and
   Tracker), notifications, widget, audio focus.
- [UI Shell](./docs/contexts/ui-shell/GLOSSARY.md): activities, pages, presentation
  models, selection, navigation, Browser search occurrences and active-task progress, Seek Control
  and the Spectrum and Tracker Displays.
- [Cover Art](./docs/contexts/cover-art/GLOSSARY.md): Picture storage, resolution and
  bitmap-loading primitives; consumers own caches.
- [Preferences & Settings](./docs/contexts/preferences-and-settings/GLOSSARY.md): typed
  preference store, preference Port, settings catalogue, Engine Options bridge.
- [Telemetry](./docs/contexts/telemetry/GLOSSARY.md): events, traces, dispatch, in-memory
  offline buffer.
- [System Services](./docs/contexts/system-services/GLOSSARY.md): Import Orchestration,
  ringtone creation, sharing/sending, plugin enumeration, permission brokering.

## Relationships

- Native Engine Gateway is upstream of VFS & Browsing, Playback, Playlist, Cover Art and
  System Services.
- VFS & Browsing supplies data to Native Engine Gateway, consumes Remote Catalogs and the
  Playlist Port for Saved Playlists.
- Cover Art consumes Pictures from Native Engine Gateway and image sources from VFS and
  Remote Catalogs; Media & OS Integration consumes its media image URIs.
- Playback uses the Playlist and VFS Ports to find candidates, and uses Native Engine Gateway
  to load tracks and create Renderers.
- Media & OS Integration projects Playback state into OS surfaces, publishes the Visualizer
  Port, and calls VFS and System Services for metadata and import actions.
  The playback track supplies the projected title, author and duration.
- System Services imports into Playlist, uses Native Engine Gateway for exact ringtone
  track loads, shares through VFS and publishes the Plugins Port.
- UI Shell consumes VFS, Playlist, Preferences, Cover Art and Plugins, talks to Playback
  through Media & OS Integration, and launches System Services actions.
- Preferences stores Feature Preferences for UI Shell, Playback and Media & OS Integration,
  and supplies Engine Options to Native Engine Gateway.
- Telemetry receives best-effort events from feature contexts but owns no domain state;
  the map shows primary emitters only.
