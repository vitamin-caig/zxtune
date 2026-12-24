# Playlist

The single durable ordered list of Playlist Tracks, plus Saved Playlist files.

## Language

**Playlist**:
The single durable ordered list of Playlist Tracks.
_Avoid_: queue, library, collection

**Playlist Track**:
A Track stored in the Playlist with a snapshot of its metadata and an Order Index.
_Avoid_: entry, item, row

**Order Index**:
The stored position of a Playlist Track in the Playlist. It orders the snapshot Playback
reads for each move.
_Avoid_: position (reserved for Playback Position), index, order

**Playlist Port**:
The cross-process contract for Playlist Tracks, statistics and Saved Playlists.
_Avoid_: provider, service, API

**Saved Playlist**:
An XSPF file exported from the Playlist and playable as a standalone sequence.
_Avoid_: playlist file (when meaning the live Playlist), library file

**Playlist Statistics**:
Counts and duration summary of the Playlist.
_Avoid_: stats, totals

**Import**:
The operation adding Tracks from Locations to the Playlist.
_Avoid_: scan, add

**Export**:
The operation writing the Playlist or a selection to a Saved Playlist.
_Avoid_: save (when meaning the Port method), dump
