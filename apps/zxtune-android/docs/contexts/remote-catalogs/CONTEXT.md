# Remote Catalogs

Owns the app's remote music sources: per-source metadata models, remote fetch and
parsing, TTL-based metadata caches, search and random feeds. Supplies VFS entries to VFS
& Browsing; does not own the VFS tree.

Paths are relative to `apps/zxtune-android/zxtune/src/main/java/app/zxtune/`.

## Responsibilities

Owns per-source Catalog contracts and models, HTML/XML fetch and parse, TTL caches,
source-specific search and random feeds, CDN/Proxy URLs and VFS root adapters, detailed
below.

Not responsibilities: generic VFS tree, content cache, archive overlay and index,
playback, UI, analytics.

## Catalog pattern

Most sources share one shape: a Catalog contract for queries and search, a remote parser,
a TTL cache over a command executor and a database, a database of entities, groupings and
timestamps, an identifier for URI building and parsing, and a VFS root adapter
(`fs/amp/Catalog.kt`).

Generic HTML index sources use the shared `httpdir` shape plus file-tree blob storage
(`fs/httpdir/Catalog.kt`, `fs/httpdir/CachingCatalog.kt`, `fs/httpdir/PathBase.kt`,
`fs/dbhelpers/FileTree.kt`).

## Sources

| Source | Model | Cache | TTL | Notes |
| --- | --- | --- | --- | --- |
| amp | Authors, groups, countries, tracks | raw SQLite v3 (`fs/amp/Database.kt`) | 30d | HTML, proxy first |
| modarchive | Authors, genres, tracks, random | raw SQLite v1 | authors/tracks 2d, genres 30d | API key gates registration |
| modland | Authors, collections, formats | raw SQLite v3 | groups 30d, tracks 14d | Track URIs may be ftp |
| zxart | Authors, parties, top | raw SQLite v3 | 7d / 1d | XML API |
| zxtunes | Authors, tracks, images | raw SQLite v3 | 30d / 7d | XML; fast search disabled online |
| ocremix | Systems, orgs, games, remixes, albums, images | Room v2 | 2-30d | HTML; album tracks from torrent |
| khinsider | Scopes, albums, tracks | Room v1 | 30d / 1d / 2d | HTML; random album |
| vgmrips | Groups, packs, tracks | Room v4 | 1d / 30d | Pack is file and archive; random pack |
| httpdir | aminet, asma, aygor, hvsc, joshw, scene | FileTree blob v2 | 1d | Tolerant HTML index parsing |

TTL declarations live in `fs/*/CachingCatalog.kt` and `fs/httpdir/CachingCatalog.kt`.

## Transport and delivery

- The multisource HTTP provider tries an ordered URI list, quarantines failing hosts with
  backoff, and forgives the first error in a chain
  (`fs/http/MultisourceHttpProvider.kt`).
- The HTTP factory binds transport to the network manager and replaces offline failures
  with a localized message (`fs/http/HttpProviderFactory.kt`).
- The network manager exposes a process-wide connectivity `StateFlow`
  (`net/NetworkManager.kt`).
- CDN builds content mirror URLs for all sources (`fs/api/Cdn.kt`). Proxy wraps only
  HTTPS origins as the first fallback for some catalogs (`fs/api/Proxy.kt`).
- OC ReMix accepts MP3 links from the mirror or the main site on remix pages. It stores
  only the relative file path; download routing remains CDN then mirror.
- `fs.api.Api` is the analytics event endpoint, not a catalog API (`fs/api/Api.kt`).

## Caching and search

- An expired TTL triggers a remote update, then a cache query; on failure the executor
  serves cached data (`fs/dbhelpers/CommandExecutor.java`).
- A Modland track lookup returns a miss after a completed lookup without a match.
  After a failed refresh, only the requested track can satisfy the cache fallback.
  Track pages require valid pagination and parseable track rows. Invalid pagination (including
  out-of-range integers) and pages reporting results but yielding no tracks fail the refresh
  with `IOException`, without committing partial data or advancing the TTL.
- Timestamp helpers offer both raw SQLite and Room lifetime APIs; both idioms coexist
  (`fs/dbhelpers/Timestamps.kt`).
- Metadata databases live under the cache database directory and are disposable
  (`utils/DatabaseUtils.kt`).
- Search is source-specific: amp uses remote search when supported, otherwise the local
  database (`fs/amp/CachingCatalog.kt`); zxtunes disables fast online search and always
  searches the database (`fs/zxtunes/CachingCatalog.kt`).
- Random feeds are source-generated: modarchive (`fs/VfsRootModarchive.java`), khinsider
  (`fs/VfsRootKhinsider.kt`, `fs/khinsider/CachingCatalog.kt`) and vgmrips
  (`fs/VfsRootVgmrips.kt`).

## Entities

DDD-lite: only lifecycle-bearing objects are aggregates.

- Aggregate root: **Catalog** per Catalog Source; owns metadata cache, remote access and
  feed generation.
- Entity: **Catalog Entry** — a source-specific item such as author, group, album or
  track.
- Value objects: Catalog Source, Catalog Identifier, TTL, Remote URI, CDN URI.
- Operations, not aggregates: Query, Search, Refresh, Random selection.

## Owned state

- Durable: none.
- Cache-resident: per-source metadata databases, TTL timestamps, file-tree blobs,
  in-memory host statistics.
- Not owned here: VFS content cache, Archive Index, Playlist, Cover Art.

## Invariants

- Catalog data is disposable cache; no user data is stored.
- Catalog URIs are stable public identities; query parameters carry entity ids.
- Random feed content is generated, not a stable listing.
- Search is source-specific; there is no universal remote search guarantee.
- A source with a missing required key is not registered.

## Ports

No IPC ports. Consumed by VFS & Browsing through provider root adapters. Depends on the
platform network manager and the HTTP fetcher.

## Code map

- `fs/api/` — Cdn and Proxy; `Api` here is analytics, not catalog.
- `fs/http/` — HTTP fetcher and multisource failover.
- `fs/httpdir/` — generic HTML index catalog.
- `fs/<source>/` — per-source Catalog, RemoteCatalog, CachingCatalog, Database,
  Identifier.
- `fs/VfsRoot<Source>.kt|java` — VFS adapters (ownership seam).
- `fs/dbhelpers/` — shared TTL, cache and DB infrastructure.

## Seams and simplification candidates

| # | Candidate | Impact | Effort | Risk |
| --- | --- | --- | --- | --- |
| 1 | Replace the duplicated Catalog/Remote/Cached/Database/Identifier shape with a shared framework. | High | High | Medium |
| 2 | Unify metadata persistence on Room and one Timestamps API. | High | Medium | Medium |
| 3 | Centralize TTL policy instead of per-source constants. | Medium | Low | Low |
| 4 | Split `fs.api` into catalog delivery (Cdn/Proxy) and Telemetry (Api). | Medium | Low | Low |
| 5 | Merge `httpdir` and per-source catalogs behind one catalog contract. | Medium | High | Medium |
| 6 | Move `VfsRoot<Source>` adapters to the Remote Catalogs side of the boundary. | Medium | Medium | Low |
| 7 | Define one Search capability with consistent remote/local fallback. | High | Medium | Medium |
| 8 | Unify random feed generation under a Feed contract. | Medium | Medium | Low |
| 9 | Define one offline/error policy; stop swallowing catalog failures. | Medium | Low | Low |
| 10 | Document and centralize cache DB invalidation and destructive migrations. | Medium | Medium | Medium |
| 11 | Decide whether each Catalog Source is its own bounded context. | High | Low | Low |

## Related contexts

- VFS & Browsing — consumes catalog entries through VFS roots.
- Native Engine Gateway — detection and archive handling for downloaded content.
- Cover Art — resolves and serves catalog image references.
- Playlist — receives Playlist Tracks from catalog selections.
- Telemetry — cache/remote events.
- Preferences & Settings — network and content settings if introduced.

## Glossary

See `GLOSSARY.md`.
