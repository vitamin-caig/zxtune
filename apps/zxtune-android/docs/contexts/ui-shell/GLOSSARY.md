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
The presentation model for browsing, filtering and searching VFS Entries. Its progress indicator
belongs to the active task.
_Avoid_: file browser, explorer

**Playlist Model**:
The presentation model for the live Playlist.
_Avoid_: playlist view model, queue model

**Listing Entry**:
A Browser presentation item for a VFS Entry, with display metadata and icons.
Search entries also carry the original occurrence; filtering does not renumber it.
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
The page combining visualizer, brief track information and seek controls.
Its Track Loop button displays Repeat Mode from the Media Model.
_Avoid_: main screen, player

**Seek Control**:
The duration and position display and scrubber, enabled only with a matching Seek Projection.
A touch drag stops sending seeks once the displayed occurrence or controller changes, and
resets the thumb to the current projection on release.

**Spectrum Display**:
The Now Playing view that polls for played spectrum while visible and playing, including
through gaps before a captured window reaches the output head.

**Tracker Display**:
The Now Playing pattern view for the current Playback ID, not the media URI. It shows the
installed renderer's next-block position, not the output head.

**Playback Controls**:
The persistent transport bar outside the pager.
Its Shuffle button displays Shuffle Mode from the Media Model.
_Avoid_: controls (bare), player bar

**Application Menu**:
The top-level menu for preferences, About, rating, power-management help and quit.
_Avoid_: main menu, options menu
