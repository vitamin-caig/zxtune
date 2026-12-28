# Remote Catalogs

The remote music sources presenting external archives as catalog entries, with cached
metadata, source-specific search and generated feeds.

## Language

**Catalog**:
A remote music source modelled as a queryable collection of entries.
_Avoid_: provider, source database, archive

**Remote Catalog**:
The live remote access and parsing layer of a Catalog.
_Avoid_: remote provider, scraper

**Cached Catalog**:
The TTL-based cache layer in front of a Remote Catalog.
_Avoid_: cache, local catalog

**Catalog Database**:
The disposable per-source metadata store behind a Cached Catalog.
_Avoid_: database, cache DB

**Catalog Source**:
A distinct remote catalog identity, such as amp, modland or vgmrips.
_Avoid_: source, provider, site

**Catalog Entry**:
A source-specific item such as an author, group, album or track.
_Avoid_: item, record, object

**Modland Track Lookup**:
A completed lookup without a matching track is a miss. On refresh failure, only the
requested track can satisfy the cache fallback; otherwise the failure propagates.

**TTL**:
The maximum age of cached catalog data before a refresh is attempted.
_Avoid_: lifetime, expiry, timeout

**HTTP Fetcher**:
The transport retrieving remote objects with source failover and host quarantine.
_Avoid_: HTTP provider, downloader

**CDN**:
The content mirror used for downloads and browse resources.
_Avoid_: content server, mirror (when meaning Cdn)

**Proxy**:
The HTTPS-origin wrapper used as an optional first source for some catalogs.
_Avoid_: HTTP proxy, proxy server

**Remote Search**:
A source-provided search operation; it may be unsupported or deliberately disabled.
_Avoid_: fast search, online search

**Random Feed**:
A Feed generated from random catalog entries.
_Avoid_: radio, random dir, shuffle source
