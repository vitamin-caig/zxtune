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
- Root resolution is internal. A composite tries subroots until one matches. If none
  match, it propagates the first failure, if any. Cancellation stops fallback
  (`fs/VfsRoot.kt`, `fs/VfsRootComposite.java`).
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
- Engine detection runs before the Archive Index write transaction. An older scan for
  the same URI cannot publish index or cover-art updates after a newer one commits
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

- Full resolve returns the target and all ancestors, nearest first, with file types and
  directory feed flags. `browse=1` returns lightweight breadcrumb rows instead, and only
  the target for files, feed directories and the global root
  (`fs/provider/ResolveOperation.kt`, `SchemaSource.kt`).
- The Provider runs registered operations on the binder thread, keys them by URI,
  interrupts their workers on cancellation, and notifies clients of progress
  (`fs/provider/Provider.kt`).
- Resolve and listing observers request `Schema.Status.COLUMNS` to read status only. With no
  operation in flight, the refresh returns an empty status cursor without starting one.
  Each client adds a stable `clientId` query parameter and filters notifications by the full
  URI. The newest primary owns the progress slot for that client and query URI. Cancellation
  removes its slot immediately; a replaced operation is never restored. Primary queries return
  their own content.
  Search observers still query partial results. Failed search-directory lookups are logged and
  treated as a miss, as before.
- The Provider also supports attached Search Sessions. Attach, detach and page reads require
  the app UID, independently of URI grants for shared files. A live directory/query pair has
  one worker and an ordered, append-only hit list. Each client can hold one attachment;
  a page read supplies an offset and does not consume hits. Completion ends the worker,
  not the session. The last detach (including on owner Binder death) removes the list
  and cancels unfinished work. This state does not survive Provider process restart.
  On `VfsProviderClient`, a replacement search or a resolve/list call on the same client
  ends the previous attachment. Page collection registers for changes before the first read;
  it rechecks a running session when notifications go quiet to detect Provider loss.
  Finishing collection does not detach the session.
  Session IDs are unique across Provider restarts; each attach attempt has a client-generated
  ID so the client can detach it even if the reply is lost.
  Failed sessions remain readable by existing attachments, but a new attachment starts a retry.
  Unacknowledged detach calls are retried by exact token with backoff in the client process.
  A replacement that fails before dispatch retains the previous handle. If the reply could have
  been lost after dispatch, the client invalidates the old handle and retires both exact tokens.
- Resolve returns an empty content cursor when the resolver yields no entry. Listing
  returns an empty content cursor only for an empty directory. An unresolved or non-directory
  listing target is reported with a directory-unavailable error row. A null primary cursor
  is a missing provider response, not an empty result (`fs/provider/Provider.kt`,
  `VfsProviderClient.kt`).
- Each feed query gets a fresh iterator and returns at most one file. Cancellation is
  checked around iterator calls without interrupting them. Failures that reach the
  provider propagate to the client; absence and exhaustion end the feed. Some sources
  still turn failures into absence (`fs/provider/Provider.kt`).
- Result-only resolve and listing return content without registering a progress operation.
  The client maps only directory-unavailable to an absent listing for Playback; other errors
  propagate. Listing checks cancellation on each entry, even if enumeration reports no progress
  (`fs/provider/VfsProviderClient.kt`).
- Playback observes `listing-changes/<folder-uri>` separately from Browser progress.
  TODO: Publish folder listing changes on this URI. There is no production publisher yet.
- The provider caches up to ten results of resolves that allow indexing. Passive resolves
  can reuse cached results but do not add entries: a raw archive file must not prevent
  a later Browser query from indexing it. The synchronous resolver returns a `Result`:
  a successful null is a miss, lookup failures are logged and retain their cause, and
  cancellation is thrown
  (`fs/provider/CachingResolver.kt`).
- Listing classifies files by archive module count; `REMOTE` and `UNKNOWN` do not mean
  what their names suggest (`fs/provider/SchemaSource.kt`).
- Notifications cover missing network, limited storage access and missing playlist
  storage (`fs/provider/NotificationsSource.kt`). Notification and file metadata queries
  return no cursor on lookup failure.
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
- VFS Port operations may return partial results. The Provider rethrows
  `OperationCanceledException` rather than returning an error row. Resolve and listing return
  their miss or directory-unavailable outcome without another cancellation check; result-only
  queries still check their cancellation signal in the Provider.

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
