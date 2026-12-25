# UI Shell

The visible interaction surface: pages, presentation models, selection, navigation and
presentation state.

## Language

**UI Shell**:
The app's visible interaction surface and the presentation models behind it.
_Avoid_: frontend, views (when meaning the whole context)

**Page**:
One of the three top-level panes: Now Playing, Playlist or Browser.
_Avoid_: screen, tab (label only), fragment

**Presentation Model**:
A lifecycle-scoped model projecting a Port or Media Model into UI state and issuing user
actions.
_Avoid_: view model (implementation term), controller

**Browser Model**:
The presentation model for browsing, filtering and searching VFS Entries.
_Avoid_: file browser, explorer

**Playlist Model**:
The presentation model for the live Playlist.
_Avoid_: playlist view model, queue model

**Listing Entry**:
A Browser presentation item for a VFS Entry, with display metadata and icons.
_Avoid_: item, row, file (when meaning presentation)

**Breadcrumb**:
A Browser path segment navigating to an ancestor VFS Entry.
_Avoid_: path entry, parent link

**Playlist Entry**:
The UI projection of a Playlist Track.
_Avoid_: track row, item row

**Browser Path Stack**:
The persisted history of browser paths and scroll positions.
_Avoid_: navigation history, back stack

**Selection**:
The set of stable identities selected in a Browser or Playlist listing.
_Avoid_: checked items, highlights

**Filter**:
A local, case-insensitive narrowing of an already loaded listing.
_Avoid_: search (reserved for VFS Search)

**Search Query**:
The text sent to VFS Search to find entries under the current directory.
_Avoid_: filter, lookup

**Now Playing**:
The page combining a logarithmic spectrum display, brief track information and seek controls.
_Avoid_: main screen, player

**Tracker Mode**:
Now Playing visualizer that highlights a render row in the current pattern. Spectrum is its
fallback, not a change to the selected mode.

**Visualizer Poller**:
Turns display requests into a cold stream of Visual Frames. Samples Spectrum or awaits Track View
changes and handles Tracker fallback. Views own drawing cadence.

**Track View**:
Snapshot from the UI's Visualizer Feed: parsed rows, the highlighted row index, and an opaque
token identifying visible content. It is not a Binder parcel or a renderer snapshot.

**Visual Frame**:
Latest data for one overlay, or Clear to hide both. Spectrum animates decay locally;
Tracker positions confirmed rows without interpolation. A previous Tracker frame can stay visible
while new pattern rows load.

**Playback Controls**:
The persistent transport bar outside the pager.
_Avoid_: controls (bare), player bar

**Application Menu**:
The top-level menu for preferences, About, rating, power-management help and quit.
_Avoid_: main menu, options menu
