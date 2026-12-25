# Preferences & Settings

Owns the app's durable typed preference store, its cross-process Port, the settings
catalogue and the bridge from app preferences to Engine Options. Feature contexts own the
meaning of their keys; this context owns storage, transport, change notification and the
user-facing catalogue.

Paths are relative to `apps/zxtune-android/zxtune/src/main/java/app/zxtune/`.
Resource paths are relative to `apps/zxtune-android/zxtune/src/main/`.

## Responsibilities

Owns the preference file and its typed values, the Port (get/list/put/delete and per-key
notifications), client facade, AndroidX DataStore adapter, value types, settings
catalogue, Engine Options bridge and watched values, detailed below.

Not responsibilities: semantic ownership of every key (feature contexts), Engine Options
themselves (Native Engine Gateway), settings activity navigation (UI Shell), analytics
identity (Telemetry), persistent-storage policy (Media & OS Integration).

## Model

### Preference Store

- The store is one private SharedPreferences file named `${packageName}_preferences`
  (`preferences/Preferences.kt`). `auth` has a separate file and is not app preference
  state.
- The Port implementation reads and writes that file in `:service`
  (`preferences/Provider.kt`), registering a change listener that notifies the per-key
  URI.
- Supported values are Boolean, Int, Long and String (`preferences/Provider.kt`,
  `preferences/DataStore.kt`). Floats and string sets are rejected by the DataStore
  adapter; the Port throws on unknown types.
- Writing a null string is a no-op, not a delete (`preferences/DataStore.kt`).
- A batch put is applied through one editor with `commit = false`; there is no
  read-modify-write transaction (`preferences/Provider.kt`).
- Deletion is exposed only as a Port `delete` with key arguments; the client does not
  wrap it (`preferences/Provider.kt`).

### Preferences Port and client

- Port URI: `content://${applicationId}.preferences`; methods are get, list and put,
  plus delete (`preferences/Provider.kt`).
- `list` returns a Bundle snapshot, optionally filtered by key prefix
  (`preferences/Provider.kt`).
- The client facade wraps binder calls in Bundles and exposes typed set conveniences
  (`preferences/ProviderClient.kt`).
- Watched string and int values observe the per-key URI and re-fetch on change; there is
  no generic watch for every type (`preferences/ProviderClient.kt`).
- The Port is non-exported and runs in `:service`
  (`apps/zxtune-android/zxtune/src/main/AndroidManifest.xml`).

### Preference DataStore

- The DataStore adapter adapts the Port to AndroidX preferences
  (`preferences/DataStore.kt`).
- It lazily loads the complete preference snapshot once and uses it for reads
  (`preferences/DataStore.kt`), while writes go through the Port and update the local
  cached snapshot.
- External changes through another client or direct SharedPreferences are not pushed into
  this cache. The adapter is a write-through snapshot, not a live view.

### Settings catalogue

- The main catalogue defines Interface, other sound/engine options and per-device
  emulation groups (`res/xml/preferences.xml`).
- The 3-channel mixer is a separate catalogue resource entered by the special
  `zxtune.sound.mixer.3` key (`res/xml/preferences_mixer3.xml`, `PreferencesActivity.kt`).
- Most catalogue keys are Engine Options under `zxtune.core.*` or `zxtune.sound.*`; the
  theme key is `ui.theme` (`res/xml/preferences.xml`, `res/values/preferences-ui.xml`).
- The catalogue is not a complete key registry; Playback, UI and Media & OS write their
  own keys outside it.

### Engine Options bridge

- The service shell starts the engine load asynchronously. On completion it reads the
  default SharedPreferences directly and subscribes the Engine Options container; session
  restore is not blocked on this (`MainService.kt`).
- The bridge seeds existing values one key at a time, then forwards changed values. Key
  removals are ignored, so the native value persists
  (`preferences/SharedPreferencesBridge.kt`).
- The adapter ignores keys outside `zxtune.`, converts Int to Long, converts Boolean to
  0/1, and parses numeric strings to numbers before forwarding; it logs and swallows
  per-key errors (`preferences/RawPropertiesAdapter.kt`).
- This path bypasses the Preferences Port and its notifications; it reads the same file
  directly.

### Known feature keys

| Owner | Keys |
| --- | --- |
| UI Shell | `ui.theme`, `ui.visualizer`, `browser_current`, `browser_<n>_path`, `browser_<n>_viewpos` |
| Playback | `last_played_path`, `last_played_position`, `playlist.navigation_mode`, `zxtune.sound.looped` |
| Media & OS Integration | `persistent_storage` |
| Engine Options catalogue | `zxtune.core.*`, `zxtune.sound.*` |

Sources: `ui/utils/ThemeUtils.kt`, `ui/visualizer/VisualizerModeModel.kt`, `ui/browser/State.kt`,
`playback/service/PlaybackServiceLocal.java`, `playback/IteratorFactory.java`,
`device/PersistentStorage.kt`, `res/xml/preferences.xml`.

## Entities

DDD-lite: only lifecycle-bearing objects are aggregates.

- Aggregate root: **Preference Store** — the single durable typed key/value map.
- Entity: **Preference** — a typed value identified by a Preference Key.
- Value objects: **Preference Key**, **Preference Value**, **Preference Snapshot**,
  **Settings Catalogue**.
- Components, not aggregates: **Preference Port**, **Preference DataStore**, **Engine
  Options Bridge**.
- Operations, not aggregates: Get, List, Put, Delete, Watch, Bridge.

## Owned state

- Durable: the default preference file and the settings catalogue resources.
- In-memory: DataStore snapshot cache, the Provider's lazy SharedPreferences handle and
  change listener.
- Not owned here: semantic key ownership, Engine Options values, analytics identity,
  persistent-storage directory, UI navigation state.

## Invariants

- There is one default app preference file; the Port is the cross-process access path.
- Port writes are asynchronous (`apply`), not synchronously committed.
- Seeding is per-key and not atomic, so native code can observe partially seeded values.
  Seeding and later writes mutate the same native Options container that detection and
  rendering read; its maps and version counter are unsynchronized, so concurrent access is
  a data race, not just a mixed snapshot.
- The process-global Options container survives service recreation, so deleted keys can
  remain until process death.

## Ports

- **Preferences Port**: `content://${applicationId}.preferences`, owner Preferences &
  Settings, process `:service`, non-exported. Supports get, list, put and delete, plus
  per-key change notifications. Client facade: `ProviderClient`.
- No other IPC surface. Consumes Engine Options only for forwarding.

## Code map

- `preferences/Provider.kt` — Port implementation and notification.
- `preferences/ProviderClient.kt` — client facade and watched values.
- `preferences/DataStore.kt` — AndroidX preference adapter and snapshot cache.
- `preferences/Preferences.kt` — default file, client and DataStore accessors.
- `preferences/SharedPreferencesBridge.kt`, `preferences/RawPropertiesAdapter.kt` —
  Engine Options bridge.
- `PreferencesActivity.kt`, `res/xml/preferences.xml`, `res/xml/preferences_mixer3.xml` —
  settings catalogue and UI host.
- `MainService.kt` — engine-load bridge setup.

## Seams and simplification candidates

| # | Candidate | Impact | Effort | Risk |
| --- | --- | --- | --- | --- |
| 1 | Assign every preference key and default to one feature context; keep Preferences a typed store only. | High | Medium | Medium |
| 2 | Remove the dual direct-SharedPreferences and Preferences Port paths, including the Engine Options bridge. | High | Medium | Medium |
| 3 | Replace stringly typed keys and Bundle values with a typed schema and generated catalogue. | High | Medium | Medium |
| 4 | Invalidate or observe the DataStore cache on external changes, or make it stateless. | High | Medium | Medium |
| 5 | Separate Engine Options from app preferences into their own store and lifecycle. | High | Medium | Medium |
| 6 | Make DataStore/client APIs asynchronous and typed, offer write completion; avoid lazy full-snapshot reads. | Medium | Medium | Low |
| 7 | Support deletion/null semantics consistently across the DataStore and Port. | Medium | Low | Low |
| 8 | Remove the mixer sub-screen special case by declaring sub-screens in the catalogue. | Low | Low | Low |
| 9 | Add a preference schema version and migration policy. | Medium | Medium | Medium |
| 10 | Define a global change stream or versioned snapshot for multi-key consumers. | Medium | Medium | Medium |
| 11 | Remove the unused float/string-set surface from the DataStore adapter or implement it. | Low | Low | Low |

## Related contexts

- UI Shell — settings activity, UI preference keys and theme/visualizer state.
- Playback — last session, Navigation Mode and Track Loop keys.
- Media & OS Integration — Persistent Storage key and Engine Options bridge consumer.
- Native Engine Gateway — Engine Options target.
- Telemetry — analytics identity (separate `auth` file), not app preferences.
- System Services — no direct preference ownership.

## Glossary

See `GLOSSARY.md`.
