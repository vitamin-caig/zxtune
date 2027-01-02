# VFS & Browsing

Owns the app's virtual file tree: local storage, remote catalogs, saved playlists,
archive contents and generated feeds as one browsable hierarchy. Defines VFS identity
and browse operations, and publishes the VFS Port.

Paths are relative to `apps/zxtune-android/zxtune/src/main/java/app/zxtune/`.

## Responsibilities

Owns the root tree, VFS Entry/Dir/File/Root and URI identity, Port operations, archive
overlay and index, content cache, local roots and notifications, detailed below.

Not responsibilities: per-source metadata catalogs (Remote Catalogs), playback state,
Playlist storage, cover-art storage, UI presentation, analytics policy.

## VFS model

### Tree and entries

- The VFS is a process singleton composing local, online, playlists and radio roots
  (`fs/Vfs.java`).
- A VFS Entry exposes URI, name, description, parent and an untyped capability lookup
  (`fs/VfsObject.kt`).
- Directories are live enumerators; there is no snapshot model (`fs/VfsDir.kt`).
- VFS file size is display text in implementation-specific units, not a byte count
  (`fs/VfsFile.kt`).
- Root resolution is internal. A composite root tries its subroots until one matches.
  If none match, it propagates the first failure, if any. Cancellation stops the lookup
  immediately (`fs/VfsRoot.kt`, `fs/VfsRootComposite.java`).
- VFS Capabilities are a string-keyed bus covering share URL, search engine, comparator,
  feed, cache path, file, download URIs, icon and icon URI, permission intent, input
  stream, file descriptor and cover-art URI; values are cast at access
  (`fs/VfsExtensions.kt`).

### Roots

- Local is the legacy file root or the Storage Access Framework root, selected by a
  feature flag (`fs/Vfs.java`).
- Network registers remote sources; modarchive only when its key is present
  (`fs/VfsRootNetwork.kt`).
- Playlists exposes Saved Playlists through the Playlist Port
  (`fs/VfsRootPlaylists.kt`).
- Radio duplicates shortcuts to random feeds; unavailable sources are skipped
  (`fs/VfsRootRadio.kt`).
- Storage Source combines API-24 volumes or legacy mounts with standard public
  directories (`fs/local/StoragesSource.kt`).

### Archive overlay and index

- The archive overlay turns archive files into browsable VFS entries. An archive root is
  both a directory and a file; archive entry identity is an Engine Subpath in the URI
  fragment, and an archive file's display size is the track duration
  (`fs/VfsArchive.java`).
- The Archive Index is built by running Engine detection inside a database transaction
  (`fs/archives/ArchivesService.java`).
- The index database version is `BuildConfig.VERSION`; upgrades are destructive and there
  is no TTL. It lives in the cache database directory (`fs/archives/Database.java`).
- Saved Playlist and AYL files are exposed as VFS directories through parsers owned by
  Playlist (`fs/VfsPlaylistDir.java`). VFS owns file recognition and directory exposure;
  Scanner owns import expansion. The parsers do not create a second Playlist.

### Content cache

- Stream opening prefers an input stream, file or file descriptor. A file without a cache
  path but with download URIs streams directly through the network; otherwise it reads
  through the content cache. Read prefers a file or descriptor, then downloads through
  the cache (`fs/Vfs.java`).
- Content-cache keys are `<scheme>/<cache path>`, with legacy host-name compatibility
  ids (`fs/Vfs.java`).
- The cache factory prefers external and internal cache directories and falls back to a
  stub (`fs/cache/CacheFactory.java`, `fs/cache/PersistentCacheDir.java`).
- Downloads are revalidated after 24 hours by comparing Last-Modified and size, written
  transactionally, and served stale on failure (`fs/dbhelpers/CommandExecutor.java`).

## VFS Port

- Resolve walks the target and its ancestor chain, nearest first. The default projection
  returns full rows. An explicit Resolve projection selects from `uri`, `name`, `isDir`,
  `hasFeed`, and `iconResource`, in the requested order. Resolve reads only requested fields;
  `iconResource` never falls back to remote thumbnails. Failure reading a requested field
  fails the whole request; an absent value is not a failure. A failed lookup of a known
  archive parent also fails Resolve rather than truncating the chain. Projection does not limit rows.
  (`fs/provider/ResolveOperation.kt`, `SchemaSource.kt`).
- Provider queries run on Binder threads. Forced Resolve lookups share a worker by exact
  target VFS URI; callers keep their own projection, parent traversal, cursor and cancellation.
  The worker reports its latest progress to attached callers. It can keep running for five
  seconds after the last caller leaves so a returning caller can rejoin. On expiry the
  Provider requests cancellation and keeps the URI reserved until that lookup exits.
  Up to four forced lookups may run across distinct URIs; callers for new URIs wait
  interruptibly when all slots are occupied. Unforced lookups do not join this work
  (`fs/provider/Provider.kt`, `SharedResolve.kt`).
- Observer reads dispatch by query type and projection and never start an operation. Resolve
  and listing use `Schema.Status.COLUMNS` for progress (a cursor with those columns and zero
  rows when no request is registered). Search uses
  `Schema.Content.COLUMNS` to drain pending rows (null when idle). Each Search request has
  its own URI key so overlapping searches cannot drain each other's rows. The client delivers
  drained Search rows before the final batch. Browser Resolve requests navigation fields;
  primary Listing and Search use the default projection.
  Each resolve/list client adds a stable `clientId` and
  filters notifications by the full URI. The newest primary owns the progress slot;
  cancellation removes the request from the observer registry immediately, including for Search.
  A replaced operation is never restored. Status polls do not join a shared lookup or extend
  its grace period. An empty resolve is a miss, an empty listing is an empty directory,
  and an unavailable directory has an error row. A null primary resolve/list
  cursor is a missing response
  (`fs/provider/Provider.kt`, `VfsProviderClient.kt`).
- Each feed query gets a fresh iterator and returns at most one file. Cancellation is
  checked around iterator calls without interrupting them. Failures that reach the
  provider propagate to the client; absence and exhaustion end the feed. Some sources
  already turn failures into absence (`fs/provider/Provider.kt`).
- The synchronous Provider resolver distinguishes entries, misses and failures. It caches up
  to ten entries from forced lookups. Unforced lookups can reuse them but cannot populate the
  cache and bypass archive analysis (`fs/provider/CachingResolver.kt`, `fs/VfsArchive.java`).
- Listing classifies files by archive module count; `REMOTE` and `UNKNOWN` do not mean
  what their names suggest (`fs/provider/SchemaSource.kt`).
- Notifications cover missing network, limited storage access and missing playlist
  storage (`fs/provider/NotificationsSource.kt`). Notification and file metadata queries
  are best-effort: the resolver logs lookup failures, and the queries return no cursor.
- File export streams raw data, or unpacked archive data through the Engine Gateway
  (`fs/provider/FileOperation.kt`).

## Entities

DDD-lite: only lifecycle-bearing objects are aggregates.

- Aggregate root: **VFS Tree** (process scope) — root composite, content cache, archive
  overlay and Archive Index.
- Entity: **VFS Entry** — identified by VFS URI; either directory or file.
- Entity: **Archive View** — identified by the base archive file VFS URI; backed by the
  Archive Index.
- Entity: **VFS Root** — a top-level source in the tree.
- Value objects: VFS URI, VFS Capability, Feed, VFS Query, VFS Notification, Storage
  Source.
- Operations, not aggregates: Browse, Search, Export, Archive indexing.

## Owned state

- Durable: none. Local files are external; Saved Playlists belong to Playlist.
- Cache-resident: Archive Index database, content cache files, resolved-object LRU
  (10 entries), process VFS tree.
- Not owned here: catalog metadata databases (Remote Catalogs), Playlist database,
  Cover Art database.

## Invariants

- Every VFS Entry has a public VFS URI.
- Content cache and Archive Index are disposable; cached content may be served stale on
  network failure.
- Search may return partial results. A failed initial lookup returns an empty Search;
  cancellation still propagates. Canceled Resolve, Listing and Search calls throw Android's
  `OperationCanceledException`, not an error row. The resolver propagates cancellation
  rather than returning a failed lookup.

## Ports

- **VFS Port**: `content://${applicationId}.vfs/...`, owner VFS & Browsing, process
  `:service`, non-exported, `grantUriPermissions`.
- No other IPC surface. Consumes the Playlist Port for Saved Playlists and the Engine
  Gateway for detection and export.

## Code map

- `fs/` — Vfs, VfsObject/Dir/File/Root, VfsExtensions, VfsRoot*, VfsArchive,
  VfsPlaylistDir.
- `fs/archives/` — Archive Index: ArchivesService, Database, DirEntry, Archive, Entry,
  Track.
- `fs/provider/` — VFS Port: Query, Provider, Schema, operations, CachingResolver,
  NotificationsSource, VfsProviderClient.
- `fs/cache/` — content cache directories.
- `fs/local/` — local identity, documents, permissions, Storage Source.
- `fs/dbhelpers/` — shared infrastructure, also used by Remote Catalogs.

## Seams and simplification candidates

| # | Candidate | Impact | Effort | Risk |
| --- | --- | --- | --- | --- |
| 1 | Decouple archive entry identity from engine Subpath with a typed VFS/Engine Location. | High | Medium | Medium |
| 2 | Move Saved Playlist and Feed ownership to Playlist and Remote Catalogs; keep VFS a facade. | Medium | Medium | Medium |
| 3 | Make Archive Index an explicit subcontext or service with its own invalidation policy. | Medium | Medium | Low |
| 4 | Define one cache ownership model for content cache, Archive Index and catalog metadata. | High | Medium | Medium |
| 5 | Replace string-keyed VFS Capabilities with typed capability interfaces. | High | Medium | Medium |
| 7 | Synchronize or isolate listing cursor building between enumeration and status threads. | Medium | Low | Medium |
| 8 | Rename or redesign `REMOTE`/`UNKNOWN` file types. | Low | Low | Low |
| 9 | Remove Radio root duplication or model it as a first-class Feed view. | Low | Low | Low |
| 10 | Unify legacy and SAF local roots behind one Storage Source contract. | Medium | Medium | Medium |
| 11 | Replace display-string file size with byte size plus formatting. | Medium | Medium | Low |
| 12 | Separate VFS Search from UI filtering and define one search contract. | Medium | Low | Low |
| 13 | Stream VFS Port results instead of polling status. | Medium | Low | Low |

## Related contexts

- Native Engine Gateway — archive detection, module export, Subpath rules.
- Remote Catalogs — online roots and entries.
- Playlist — Saved Playlists and Playlist Port.
- Playback — VFS entries for file playback.
- Cover Art — VFS entries for external image references.
- UI Shell — primary VFS Port client.
- Telemetry — cache and remote events.

## Glossary

See `GLOSSARY.md`.
