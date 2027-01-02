# VFS & Browsing

The virtual file tree presenting local, remote, playlist, archive and feed sources as one
browsable hierarchy.

## Language

**VFS**:
The app's virtual file tree over local, remote, playlist, archive and feed sources.
_Avoid_: file system, browser

**VFS Tree**:
The process-scoped composition of roots, entries and caches.
_Avoid_: root tree, VFS instance

**VFS Entry**:
A browsable object in the VFS; a directory or a file.
_Avoid_: Item, node, object

**VFS URI**:
The public identity of a VFS Entry.
_Avoid_: Location (engine term), path, identifier

**VFS Root**:
A top-level source in the VFS tree.
_Avoid_: Root (bare), provider

**VFS Capability**:
An optional behavior or data attached to an entry, such as Feed, Search, Download or
Cover Art URI.
_Avoid_: extension, feature, property

**VFS Port**:
The cross-process contract for VFS queries, including browser resolution and listings.
Resolution distinguishes a miss from a lookup failure and propagates cancellation separately.

**Shared Resolve Lookup**:
A single in-flight forced lookup per exact target VFS URI. Requests share its lookup result
and latest progress, but own their response and cancellation.
_Avoid_: provider, service, API

**VFS Query**:
One request to the VFS Port. Resolve returns the target and its ancestor chain. A Resolve
projection selects fields to read, not rows; a requested field failure fails the request.
Resolve and listing progress is scoped to a client and
its provider query URI. Observer projections read progress or pending search rows without
starting a new query. Cancellation immediately hides the request from new observer reads.
_Avoid_: operation, call

**VFS Notification**:
A contextual message for a VFS URI, such as missing network or storage access.
_Avoid_: warning, error

**Browse**:
Navigation through VFS directories.
_Avoid_: navigate, explore

**Search**:
A VFS operation finding files under a directory via a source Search engine or a recursive
scan. A failed initial lookup returns no results, but cancellation still propagates.
On success the client delivers drained rows before the final batch.
_Avoid_: filter (reserved for UI), query (reserved for VFS Query)

**Archive View**:
The VFS facade exposing archive contents as directories and files.
_Avoid_: archive browser, virtual archive

**Archive Index**:
The disposable metadata index of archive entries.
_Avoid_: archive cache, archive database

**Feed**:
A VFS directory whose contents are generated on demand, not a fixed listing.
The VFS Port draws at most one file per query and retains no iterator between draws.
_Avoid_: radio (label only), random dir

**Storage Source**:
A source of local storage roots or standard public directories.
_Avoid_: storage provider, mount source

**Content Cache**:
The disposable local copy of remote file data.
_Avoid_: file cache, download cache
