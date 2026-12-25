# UI Shell

Owns the app's visible interaction surface: activities, pages, fragments, presentation
models, selection, navigation and presentation state. It translates user actions into Port
and MediaSession operations; it is not the authority for any domain state.

Paths are relative to `apps/zxtune-android/zxtune/src/main/java/app/zxtune/`.
Resource paths are relative to `apps/zxtune-android/zxtune/src/main/`.

## Responsibilities

Owns activities, the three pages and playback controls, navigation, presentation models,
selection/filter/search/view-position state, now-playing presentation, dialogs, the app
menu and UI-owned preference persistence, detailed below.

Not responsibilities: playback state (Playback), Playlist contents (Playlist), VFS
browsing (VFS & Browsing), preference storage (Preferences & Settings), media session and
OS surfaces (Media & OS Integration), sharing/import/ringtone execution (System
Services). The zero-UI result and sharing activities are documented in System Services;
this context only launches them.

## Model

### Shell and pages

- The main activity hosts a ViewPager with three pages in fixed order — Now Playing,
  Playlist, Browser — and a playback-controls bar outside the pager (`MainActivity.kt`,
  `res/layout/main_activity.xml`).
- It is `singleTop`, exported and handles `VIEW` for media and archive MIME types
  (`apps/zxtune-android/zxtune/src/main/AndroidManifest.xml`).
- It drops the launch intent after recreation to avoid replaying it, installs the
  MediaController for the activity, and plays a `VIEW` URI once (`MainActivity.kt`).
- Pages report visibility through the pager. Only the visible Browser enables its back
  handler; Now Playing forwards visibility to the Visualizer (`MainActivity.kt`,
  `BrowserFragment.kt`, `NowPlayingFragment.kt`).
- The preferences activity is a UI host only: it installs the Preferences DataStore and
  swaps in the mixer sub-screen (`PreferencesActivity.kt`).
- The app menu opens preferences, About, store rating, power-management troubleshooting
  and quit. Quit stops the service, finishes the affinity and exits the process
  (`ApplicationMenu.kt`).

### Browser page

- The Browser model combines a Browse/Listing snapshot, a local filter and a dynamic
  Search result into one state (`ui/browser/Model.kt`).
- Browse uses lightweight resolve rows. Only the target can trigger playback, if it is
  a file or feed; an ordinary directory is listed with its breadcrumbs (`ui/browser/Model.kt`).
- Parent navigation browses the global root with at most one breadcrumb. Otherwise it
  lists saved ancestors nearest first, skipping listing failures but propagating
  cancellation. An empty listing succeeds (`ui/browser/Model.kt`).
- Search reads partial file results from a dedicated VFS Search attachment. The Browser keeps it
  through completion, and releases it on replacement, dismissal, committed Browse departure or
  Model clear. Each Listing Entry retains its original occurrence through filtering; stale bound
  rows are ignored. Activation still resolves with archive indexing: containers open normally,
  and only playable hits send a Search Selection. Search does not add breadcrumbs or a Back step
  (`ui/browser/Model.kt`, `BrowserFragment.kt`).
- The fragment owns breadcrumbs, listing, root shortcut, search view, selection tracking
  and progress/notification/error presentation (`BrowserFragment.kt`).
- The selection "add" action goes through the System Services permission gate and then
  starts Import (`BrowserFragment.kt`).
- Browser path and view position form a stack persisted under `browser_current`,
  `browser_<n>_path` and `browser_<n>_viewpos`; moving to a nested or ancestor path
  preserves the stack, otherwise it resets (`ui/browser/State.kt`).
- The search query is saved in instance state; the filter is local presentation state
  (`BrowserFragment.kt`).

### Playlist page

- The Playlist model observes Playlist Port content and folds it together with the local
  filter (`ui/playlist/Model.kt`). Sort, move, delete and delete-all are Port operations
  (`ui/playlist/Model.kt`).
- The fragment owns the toolbar, sort submenu, selection tracking, drag-and-drop move and
  empty-state presentation (`PlaylistFragment.kt`, `ui/playlist/ViewAdapter.kt`).
- Activating an entry plays the Playlist Track URI, never the raw Location, through the
  MediaController (`PlaylistFragment.kt`).
- Now-playing highlighting comes from MediaSession metadata: the media id is parsed as a
  Playlist URI and mapped back to a Playlist Track id (`PlaylistFragment.kt`).
- Save and statistics are dialogs. Save first checks the VFS Playlists notification for
  missing persistent storage, then opens the name dialog; statistics reads Playlist
  statistics with the current selection (`PlaylistFragment.kt`).

### Now Playing and global controls

- Now Playing composes the Visualizer, Brief and Seek fragments
  (`res/layout/now_playing.xml`).
- `ui.visualizer` stores Off, Spectrum or Tracker; Tracker is the default. Tracker
  shows monospaced rows over cover art with a transparent background. The font scales down
  to fit, but never below the layout minimum; remaining overflow is trimmed at the right.
  At full font size the pattern pane is centered horizontally. The selection
  band stays centered vertically even at pattern boundaries. The layout uses the theme's
  primary text color. Only the selected row is opaque: it reverses the theme's text and
  background colors. Both overlays poll only on the visible, started Now Playing page during
  playback. On playback stop, polling stops, Spectrum bars decay to zero, and Tracker keeps its
  last displayed rows and highlight. The Visualizer Poller adapts the Media
  Model's synchronous `Visualizer` through the Main-safe `VisualizerClient` and keeps
  the Spectrum animation when switching from Tracker fallback to direct Spectrum on the same
  endpoint. The switch starts a fresh polling loop. Frame delivery decides when to clear the
  display; the Spectrum view resets its animation when hidden, not when a sample arrives.
  Tracker falls back immediately when a sample has no usable frame. A null first Binder
  read also starts fallback: it cannot distinguish unsupported Tracker from a replacement
  in progress. Failed, pending or observably superseded samples leave the display alone.
  Fallback never changes the saved mode. Tracker draws
  nothing if its padded viewport cannot fit one minimum-size row and column; this does not
  trigger fallback. Both views handle their own drawing size. The fragment
  owns view lifetime and hides overlays on view stop, even after frame collection is cancelled.
  Each overlay shows itself on render and hides itself on request.
  Reads run on IO. Each collection serializes reads of each kind through its polling loops;
  a recreated view can overlap a retiring read from another collection.
  Each `VisualizerClient` owns a parsed-row cache: a 512 KiB estimated LRU keyed by
  generation and nonnegative pattern index.
  A Tracker sample must match the Playback ID from MediaSession playback state. After a text
  lookup, a missing or changed generation/pattern discards the sample rather than starting fallback.
  The poller reuses the client for equal endpoints until selection changes endpoints or the view
  stops. Reads return failures as results and propagate cancellation. The poller paces Tracker
  sampling and emits only visible changes (rows or highlighted line).
  Each display request can produce multiple frames. The fragment collects one cold frame flow and
  routes frames to the views. Polling is paced separately from drawing. A blocked Binder read
  runs on IO and can delay switching or restarting the visualizer, including clearing it on
  Off or tab hide. View lifecycle stop still hides both overlays immediately.
  The mode label and cover art use separate lifecycle collection and do not wait for Binder.
  Spectrum immediately decays between samples by elapsed time. If fewer bars fit than there
  are bands, each bar shows the peak of its band group so the whole range remains visible.
  Tracker places each confirmed row under the selection band immediately, without
  interpolating between rows.
  Changing the Playback ID (even for the same URI) or endpoint, leaving Tracker mode, or losing
  visibility clears the displayed pattern. Direct Spectrum ignores Playback ID changes.
  Each overlay reports rendering metrics on view lifecycle destruction, not detachment,
  and skips the report if it never drew a frame. Spectrum keeps `ui/visualizer`: it accumulates
  counters across animation runs and sends one analytics event at view destruction if any frame
  was posted.
  Tracker emits `ui/visualizer/tracker`:
  `w`/`h` are the latest padded drawing dimensions in pixels, `frames` counts draws,
  `resync` counts draws over the refresh interval sampled at attachment (60 Hz fallback),
  and `avg` is mean draw time in microseconds. `cols`/`rows` are the latest whole-cell
  capacity and `fontsize` is rounded
  pixels. Draw time includes text fitting when needed, not the interval between draws.
- The Brief fragment presents title, subtitle, strings or comment from MediaMetadata
  (`ui/BriefFragment.kt`). The Information fragment presents location, title, author,
  program, comment and strings (`ui/InformationFragment.kt`).
- The playback controls map play/pause, previous, next and shuffle to MediaSession
  transport calls. Play/pause is stop/play because pause is not a Playback state
  (`PlaybackControlsFragment.kt`).
- The track menu adds the current item and opens share/send, ringtone, properties and
  sound controls (`PlaybackControlsFragment.kt`).
- Seek maps the seek bar to `seekTo` and the track button to Track Loop. Sound controls
  read and write the current channel mask through MediaSession custom commands
  (`SeekControlFragment.kt`, `SoundControlFragment.kt`).

### Dialogs and secondary surfaces

- Saved Playlist save and overwrite state is a presentation-model flow over Playlist Port
  names (`ui/playlist/PlaylistSaveFragment.kt`).
- Statistics and ringtone dialogs call the Playlist Port and Ringtone service
  respectively (`ui/playlist/PlaylistStatisticsFragment.kt`, `ui/RingtoneFragment.kt`).
- Persistent-storage setup is a message dialog that launches the supplied system action
  (`ui/PersistentStorageSetupFragment.kt`).
- About reads app and system information and queries the Plugins Port on a background
  dispatcher (`ui/AboutFragment.kt`).

## Entities

DDD-lite: no lifecycle-bearing domain aggregate.

- Aggregate root: none.
- Entity: **Browser Model**, **Playlist Model**, **Save Model** — lifecycle-scoped
  presentation models, not domain aggregates.
- Value objects: **Listing Entry**, **Breadcrumb**, **Playlist Entry**, **Search Query**,
  **Filter**, **Selection**, **View Position**.
- Operations, not aggregates: Browse, Search, Filter, Select, Play, Save, Sort, Move,
  Delete, Show Properties.

## Owned state

- In-memory: page composition, tab visibility, selections, filters, scroll positions,
  open dialogs, transient ViewPager state.
- Durable through Preferences: Browser Path Stack, UI preference `ui.visualizer`, and the
  UI-owned `ui.theme` key. UI Shell owns their meaning; Preferences owns their storage.
- Not owned here: Playback Session, Playlist database, VFS tree, cover art, MediaSession,
  preferences storage, import/ringtone/sharing jobs.

## Invariants

- UI Shell is not a source of truth for domain state; it projects Ports and the Media
  Model.
- The Browser Path Stack is presentation history, not VFS navigation authority.
- The Browser ignores progress callbacks from superseded or completed tasks.
- Search query survives instance-state recreation; presentation models are not durable.

## Ports

UI Shell owns no IPC port. It consumes:

- **VFS Port** for browser resolve, listing, search and notifications.
- **Playlist Port** for content, mutations, save and statistics.
- **Preferences Port/DataStore** for UI state and the settings screen.
- **Media Browser Service / MediaController** through the Media Model for playback and
  metadata.
- **Visualizer Port** through the Media Model.
- **Cover Art Port** for listing icons and cover art.
- **Plugins Port** for the About screen.
- System Services entry points for import, ringtone, sharing/sending and permission
  requests.

## Code map

- `MainActivity.kt`, `PreferencesActivity.kt`
- `ui/ApplicationMenu.kt`, `ui/ViewPagerAdapter.java`
- `ui/browser/` — BrowserFragment, Model, State, ListingEntry, BreadcrumbsEntry, adapters.
- `ui/playlist/` — PlaylistFragment, Model, Entry, ViewAdapter, Save/Statistics dialogs.
- `ui/NowPlayingFragment.kt`, `PlaybackControlsFragment.kt`, `SeekControlFragment.kt`,
  `SoundControlFragment.kt`, `BriefFragment.kt`, `InformationFragment.kt`.
- `ui/VisualizerFragment.kt` — visualizer lifecycle and overlay selection.
- `ui/visualizer/` — mode model, display data selection and rendering.
- `ui/RingtoneFragment.kt`, `ui/PersistentStorageSetupFragment.kt`, `ui/AboutFragment.kt`.

## Seams and simplification candidates

| # | Candidate | Impact | Effort | Risk |
| --- | --- | --- | --- | --- |
| 1 | Introduce an application facade so fragments and models stop talking directly to VFS, Playlist, Preferences, Cover Art, the Media Model and System Services. | High | Medium | Medium |
| 2 | Define one navigation/presentation contract instead of ViewPager page discovery and per-fragment back handling. | Medium | Medium | Low |
| 3 | Remove duplicated selection/toolbar/empty-state/listing patterns between Browser and Playlist. | Medium | Medium | Low |
| 4 | Make pause a first-class UI action once Playback supports it; stop presenting pause as stop. | High | Medium | Medium |
| 5 | Unify Browser filter and VFS Search semantics so users see one search behavior. | Medium | Low | Low |
| 6 | Remove the Playlist UI dependency on MediaSession metadata ids for now-playing highlighting. | Medium | Medium | Low |
| 7 | Move Browser Path Stack key management behind a typed UI state store. | Medium | Low | Low |
| 8 | Make Visualizer preference read/write asynchronous and event-driven, or fold it into a UI mode model. | Low | Low | Low |
| 9 | Replace the special-case mixer preference key in the preferences activity with a declared sub-screen contract. | Low | Low | Low |
| 10 | Remove work tied to destroyed fragments, including main-scope saves. | Medium | Low | Low |
| 11 | Give the app menu's external actions (rate, problems, quit) an explicit platform-services contract. | Low | Low | Low |
| 12 | Make the save model use a cancellable view-model-scoped save operation. | Low | Low | Low |
| 13 | Move zero-UI system activities out of the UI Shell activity namespace. | Low | Low | Low |

## Related contexts

- VFS & Browsing — browser listings, parents, search and notifications.
- Playlist — content, mutations, save and statistics.
- Playback — playback semantics behind Media & OS Integration.
- Media & OS Integration — Media Model, controller, metadata, cover art and visualizer.
- Cover Art — listing icons and cover art.
- Preferences & Settings — preference store and settings catalogue.
- System Services — import, ringtone, sharing/sending and permission requests.
- Telemetry — UI events.

## Glossary

See `GLOSSARY.md`.
