# Cover Art

Owns the app-facing image library: raw Picture storage, image references, album-art
selection and the Cover Art Port. Supplies bitmap-loading primitives; consumers own their
bitmap caches.

Paths are relative to `apps/zxtune-android/zxtune/src/main/java/app/zxtune/`.

## Responsibilities

Owns embedded Pictures, derived image/icon blobs and external-image references, cover-art
resolution and album-art selection, the Cover Art Port, media-metadata URIs and cleanup,
detailed below.

Not responsibilities: engine Picture detection (Native Engine Gateway), image sources
(VFS and Remote Catalogs), UI rendering (UI Shell), media metadata ownership (Media & OS
Integration).

## Model

### Pictures and references

- A process service adds pictures, icons and inferred/bound references, and resolves
  cover and album art (`coverart/CoverartService.kt`).
- The database is Room v4: content-addressed image blobs and references keyed by path,
  subpath and type; a target is a blob id or URI (`coverart/Database.kt`).
- Reference types: direct picture, bound picture, inferred picture, direct icon, bound
  icon (`coverart/Database.kt`).
- Picture identity is content-based: CRC32 over the two data halves combined
  (`coverart/Database.kt`).
- The database lives in the cache database directory and uses destructive migrations
  (`coverart/Database.kt`).

### Resolution and selection

- Embedded pictures are stored only if no direct picture is known; adding one decodes,
  scales and stores image and icon variants (`coverart/CoverartService.kt`).
- Directory resolution walks the VFS parent chain, checks cached references then the
  cover-art capability, and caches inferred/bound references
  (`coverart/CoverartService.kt`).
- Archive resolution prefers archive-bound images, then archive images by tree distance
  and filename priority (`coverart/CoverartService.kt`).
- Filename heuristics score extensions and cover-like stems and suppress DCIM-like names
  (`coverart/AlbumArt.kt`).
- Album-art selection prefers the same directory, then the nearest nested or parent
  candidate (`coverart/CoverartService.kt`).

### Cover Art Port

- URI grammar: `raw/<id>`, `res/<drawableRes>`, `image/<path>`, `icon/<path>`
  (`coverart/Query.kt`).
- The Provider serves raw blobs, drawable icons, cached images and VFS images through
  file and typed-asset opening and a pipe (`coverart/Provider.kt`).
- `get_media_uris` returns MediaMetadata art, album-art and display-icon URIs
  (`coverart/Provider.kt`). It checks the requested Location for a Direct Picture first,
  then falls back to the resolved VFS URI with the same Subpath for a Direct Picture
  or Album Art.
- A client facade wraps the media-URI call (`coverart/CoverartProviderClient.kt`).

### Caches and integration

- The encoded-byte LRU is 1 MiB: it caches misses and image/resource results, not raw or
  icon results (`coverart/CoversSource.kt`).
- The bitmap loader provides per-consumer LRUs: Media & OS Integration uses two
  (`device/media/MediaModel.kt`, `device/media/StatusPublisher.kt`), UI Shell one for
  browser icons (`ui/browser/ListingViewAdapter.kt`).
- The Engine Gateway feeds embedded and detected pictures into Cover Art
  (`core/Core.java`).
- Media & OS Integration queries media URIs and preloads album art for older SDKs
  (`device/media/StatusPublisher.kt`).

## Entities

DDD-lite: only lifecycle-bearing objects are aggregates.

- Aggregate root: **Cover Art Library** — process-scoped, persisted cache of Pictures and
  Cover Art References.
- Entity: **Picture** — content-addressed image blob.
- Entity: **Cover Art Reference** — maps a VFS URI plus Subpath plus kind to an Image
  Target.
- Value objects: Image Target, Album Art selection, Cover Art Query.
- Operations, not aggregates: Add Embedded, Add Picture, Resolve, Select Album Art,
  Cleanup.

## Owned state

- Durable: none.
- Cache-resident: the Cover Art database (pictures and references) and the encoded-byte
  LRU. Per-consumer bitmap-loader caches are owned by Media & OS Integration and UI Shell.
- Not owned here: engine Pictures (Native Engine Gateway), VFS image files, media
  metadata.

## Invariants

- Picture identity is content-based; identical bytes deduplicate.
- Raw blobs are authoritative; image and icon references may be blobs or URLs.
- A cached "no image" reference is a real answer, not absence of a decision.
- Direct, bound and inferred pictures have distinct priorities; queries order by type.
- Cover art is disposable and may be regenerated.
- The Cover Art Port is externally reachable and must be treated as an exported surface.

## Ports

- **Cover Art Port**: `content://${applicationId}.coverart/...`, owner Cover Art, process
  `:service`, exported without permission. Supports raw/res/image/icon URI cases, file and
  typed-asset opening, and the media-URI call.

## Code map

- `coverart/CoverartService.kt` — add/resolve/select operations.
- `coverart/Database.kt` — Room entities, DAO, image hashing.
- `coverart/Provider.kt`, `coverart/Query.kt`, `coverart/CoverartProviderClient.kt` —
  Cover Art Port.
- `coverart/CoversSource.kt` — encoded-byte LRU.
- `coverart/BitmapLoader.kt`, `coverart/ImageView.kt` — bitmap loading for UI and media.
- `coverart/AlbumArt.kt` — filename-based album-art heuristics.
- `core/Core.java` — embedded picture contribution.
- `device/media/StatusPublisher.kt`, `device/media/MediaModel.kt` — media/UI consumers.

## Seams and simplification candidates

| # | Candidate | Impact | Effort | Risk |
| --- | --- | --- | --- | --- |
| 1 | Remove or permission-gate the exported Port. | High | Low | Medium |
| 2 | Unify pictures, URIs, reference kinds, icons and bitmap caches. | High | Medium | Medium |
| 3 | Add Picture source kind and module association at the Engine Gateway. | Medium | Low | Low |
| 4 | Move embedded-picture contribution to an explicit Engine Gateway callback. | Medium | Medium | Low |
| 5 | Add database size/eviction policy. | Medium | Medium | Low |
| 6 | Unify the media model and status publisher bitmap caches. | Medium | Low | Low |
| 7 | Replace destructive migrations with a cache version policy. | Medium | Medium | Low |
| 8 | Implement or remove the unused provider query/insert/update/delete surface. | Low | Low | Low |
| 9 | Make album-art heuristics observable and configurable. | Medium | Medium | Low |
| 10 | Decide whether Cover Art depends on VFS or receives candidates. | Medium | Medium | Medium |
| 11 | Define cache behavior for randomized cover-art URLs consistently. | Low | Low | Low |

## Open questions

- Add a database size or eviction policy?
- Carry Picture source kind and Track association through the Engine Gateway?
- Make album-art selection deterministic and observable?
- Own all bitmap caches in one context?

## Related contexts

- Native Engine Gateway — Picture contribution.
- VFS & Browsing — image files and parent-chain resolution.
- Remote Catalogs — source-provided image URIs.
- Media & OS Integration — media metadata URIs and lockscreen art.
- UI Shell — cover-art display and bitmap loading.

## Glossary

See `GLOSSARY.md`.
