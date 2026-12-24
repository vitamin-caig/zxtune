# Cover Art

The app-facing image library storing Pictures, resolving references and serving cover art
and icons.

## Language

**Cover Art**:
The app-facing image associated with a Track, archive or directory.
_Avoid_: artwork, artwork image

**Cover Art Library**:
The persisted cache of Pictures and Cover Art References.
_Avoid_: image database, art store

**Picture**:
The stored, content-addressed image blob; the engine-provided payload that may become a
Picture is defined by the Native Engine Gateway.
_Avoid_: bitmap, thumbnail

**Cover Art Reference**:
A link from a VFS URI plus Subpath plus kind to an Image Target.
_Avoid_: image link, association, binding

**Image Target**:
The Picture blob or image URI a Cover Art Reference resolves to.
_Avoid_: source, value

**Direct Picture**:
A Picture stored for the exact object.
For media lookup, the requested URI takes priority over a resolved URI alias.
_Avoid_: embedded art, local art

**Bound Picture**:
An external image explicitly associated with an object.
_Avoid_: explicit art, linked art

**Inferred Picture**:
An external image chosen from a related or parent object.
_Avoid_: inherited art, derived art

**Icon**:
A small derived image used for display.
_Avoid_: thumbnail, preview

**Album Art**:
The selected main image for a Track or album.
_Avoid_: cover (bare), artwork

**Cover Art Port**:
The cross-process contract for serving cover art and media image URIs.
_Avoid_: provider, image service, API

**Cover Art Query**:
A request for raw, resource, image or icon content.
_Avoid_: image request, fetch

**Cover Art Resolution**:
Walking references and the VFS parent chain to find an image.
_Avoid_: lookup, inference
