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
Resolve and listing can return content without progress notifications (result-only).
An empty content response means no resolved entry or an empty directory; a directory-unavailable
error means there is no directory listing. A missing primary resolve or listing response is an
I/O failure.
Listing-change observers can invalidate a folder listing independently of query progress;
publishing those changes is still TODO.
The VFS provider can resolve an object without forcing archive indexing or populating the
resolved-object cache.
_Avoid_: provider, service, API

**VFS Query**:
Resolve and listing progress is scoped to a client and its provider query URI.
One request to the VFS Port. Full resolve returns the target and all ancestors with file
types and directory feed flags. Browser resolve returns lightweight rows, target first,
with ancestors only for browsable directories.
_Avoid_: operation, call

**VFS Notification**:
A contextual message for a VFS URI, such as missing network or storage access.
_Avoid_: warning, error

**Browse**:
Navigation through VFS directories.
_Avoid_: navigate, explore

**Search**:
A VFS operation finding files under a directory via a source Search engine or a recursive
scan.
_Avoid_: filter (reserved for UI), query (reserved for VFS Query)

**Search Session**:
The Provider-owned worker and ordered hits for a directory and search text. Clients
read pages independently. The session remains available until the last client detaches,
even after the worker finishes.
Each occurrence is identified by its offset within that session, not by its VFS URI.
Attach, detach and page reads are app-only, independently of file-sharing grants.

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
