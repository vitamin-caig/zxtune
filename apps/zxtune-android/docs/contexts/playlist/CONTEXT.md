# Playlist

Owns the app's single durable ordered list of Tracks, its cross-process Port and Saved
Playlist files. It is the library Playback navigates and System Services imports into.

Paths are relative to `apps/zxtune-android/zxtune/src/main/java/app/zxtune/`.

## Responsibilities

Owns the Playlist database, Port, Saved Playlist export and XSPF/AYL parsers, Order Index,
Statistics and Track metadata snapshots, detailed below.

Not responsibilities: current playback item and position (Playback), import orchestration
(System Services), Track detection and metadata (Native Engine Gateway and Remote
Catalogs), VFS, UI presentation.

## Model

### Playlist and Playlist Track

- The database is durable, not cache-wrapped and version 2 (`playlist/Database.java`).
- It stores tracks (location, author, title, duration and properties), positions (the
  order) and a view joining them (`playlist/Database.java`).
- A Playlist Track has at most one Order Index. Inserting one creates a track row and a
  position row; the same Location may repeat (`playlist/Database.java`).
- The Playlist Track DTO carries row id, Engine Location, title, author and duration; its
  URI is `content://${applicationId}.playlist/items/<id>` (`playlist/Item.java`).
- Track metadata is a snapshot taken at insert or update and may be stale; Playback
  combines it with the live module for program, comment, strings and size
  (`playback/service/ItemLoader.kt`).

### Order and operations

- The Order Index is the stored position; the joined view orders by it
  (`playlist/Database.java`).
- Playback reads fresh ordered snapshots through the Playlist Port and observes changes to
  refresh its Shuffle view. It treats a missing cursor as a query failure and an empty cursor
  as a valid result with no rows.
- Sort deletes all positions and re-inserts track ids ordered by the requested field
  (`playlist/Database.java`).
- Move rewrites the positions of the affected range (`playlist/Provider.kt`).
- Delete removes the track and its position through a trigger (`playlist/Database.java`).
- Insert always appends (`playlist/Provider.kt`).
- Statistics report total tracks, distinct locations and total duration
  (`playlist/Database.java`, `playlist/Statistics.java`).

### Playlist Port

- URI types: all items, one item, statistics and saved (`playlist/PlaylistQuery.java`).
  The default all-items query copies ordered rows in one database transaction
  (`playlist/Database.java`).
- Methods: query, insert, delete, update, `sort`, `move` and `save`
  (`playlist/Provider.kt`).
- Runs in `:service` and is non-exported.
- The client observes content with a one-second debounce and re-queries the full list
  (`playlist/ProviderClient.kt`).
- The playlist-URI predicate is broader than the id extractor: statistics and saved URIs
  pass the former and are rejected by the latter (`playlist/PlaylistQuery.java`).
- Also used by System Services import and VFS Saved Playlists.

### Saved Playlist

- Saved Playlists are XSPF files under `ZXTune/Playlists` in Persistent Storage
  (`playlist/xspf/XspfStorage.kt`).
- The builder writes XSPF 1 with a ZXTune extension, playlist name and items, and track
  location, creator, title and duration; extended properties are not stored
  (`playlist/xspf/Builder.kt`, `playlist/xspf/Schema.kt`).
- The parser accepts ZXTune desktop paths and v1 escaped text
  (`playlist/xspf/XspfIterator.kt`); AYL is an import-only reference format
  (`playlist/AylIterator.java`).
- A Saved Playlist is a file, not a second library: VFS and Scanner invoke the parsers to
  expose or expand it; browsing and import stay outside Playlist. Opening it does not add
  Tracks to the live Playlist.

### Import

- System Services orchestrates import (`ScanService`): it scans Locations, builds
  Playlist Tracks and inserts them through the Playlist Port.
- Playlist accepts inserts and maintains order; it does not scan or detect Tracks.

## Entities

DDD-lite: only lifecycle-bearing objects are aggregates.

- Aggregate root: **Playlist** — the single durable ordered list.
- Entity: **Playlist Track** — row id; location, metadata and Order Index.
- Entity: **Saved Playlist** — an XSPF file with a name and document URI.
- Value objects: Order Index, Location, Playlist Statistics.
- Operations, not aggregates: Import, Export, Sort, Move.

## Owned state

- Durable: Playlist database (tracks and positions) and Saved Playlist XSPF files.
- Not owned here: current item and position (Playback and Preferences), authoritative
  Track metadata (Native Engine Gateway and Remote Catalogs), import orchestration.

## Invariants

- Exactly one Playlist exists; the app has no multi-playlist library.
- Order Index is authoritative for Playlist order.
- Playlist Track identity is the row id; location may repeat.
- Insert appends a new Playlist Track and Order Index.
- The current Track and position are not stored in the Playlist.
- Sort and Move rewrite positions transactionally.
- Insert and delete do not notify observers; callers notify.

## Ports

- **Playlist Port**: `content://${applicationId}.playlist/...`, owner Playlist, process
  `:service`, non-exported. Exposes items, statistics and saved playlists; methods
  `sort`, `move`, `save`.

## Code map

- `playlist/Provider.kt` — Port implementation.
- `playlist/Database.java` — schema, order, statistics.
- `playlist/PlaylistQuery.java` — URI grammar and selections.
- `playlist/Item.java`, `playlist/Statistics.java` — DTOs.
- `playlist/ProviderClient.kt` — client facade and observation.
- `playlist/xspf/` — Saved Playlist builder, parser, schema and storage.
- `playlist/AylIterator.java`, `playlist/References*.java` — import-only reference formats.

## Seams and simplification candidates

| # | Candidate | Impact | Effort | Risk |
| --- | --- | --- | --- | --- |
| 1 | Support multiple named Playlists, or one Playlist plus Saved Playlists. | High | High | Medium |
| 2 | Add a first-class queue if playback needs sequencing beyond the Playlist. | High | Medium | Medium |
| 3 | Refresh Track metadata on play or expose a metadata version. | Medium | Medium | Low |
| 4 | Remove the UI entry dependency from the client facade. | Medium | Low | Low |
| 5 | Align the playlist-URI predicate and id extractor. | Medium | Low | Low |
| 6 | Move import orchestration out of System Services. | Medium | Medium | Medium |
| 7 | Move XSPF/AYL detection and reference expansion out of VFS and Scanner. | Medium | Medium | Medium |
| 8 | Remove blocking `runBlocking` from saved-playlist Port paths. | Medium | Medium | Low |
| 9 | Define Saved Playlist overwrite and duplicate-name semantics. | Low | Low | Low |
| 10 | Prevent data loss on failed database upgrade. | High | Medium | Medium |
| 11 | Persist Playlist Track and Order Index, or declare them Playback-owned. | Medium | Medium | Medium |
| 12 | Batch position updates in Move. | Low | Low | Low |

## Open questions

- Multiple named Playlists?
- First-class queue?
- Refresh metadata on play?
- Persist current Track and Order Index?
- Move import from System Services into Playlist?
- Move Saved Playlist detection/expansion out of VFS and Scanner?
- Make the Playlist Port fully asynchronous?

## Related contexts

- Playback — consumes Tracks and Order Index through the Port.
- System Services — imports.
- Native Engine Gateway — Track locations and metadata.
- VFS & Browsing — Saved Playlist files and import sources.
- Preferences & Settings — last played path and position.
- UI Shell — presentation and editing.

## Glossary

See `GLOSSARY.md`.
