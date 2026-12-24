# System Services

The zero-UI system-facing actions: Import Orchestration, Ringtone creation, sharing and
sending, plugin enumeration and external-action brokering.

## Language

**Import Orchestration**:
The System Services job expanding Locations and inserting detected Tracks into the
Playlist.
_Avoid_: Import (owned by Playlist), scan, add

**Import Job**:
One running Import Orchestration with progress, cancellation and completion.
_Avoid_: scan task, batch

**Import Request**:
The Locations and trigger starting an Import Job.
_Avoid_: scan request, path list

**Ringtone Job**:
One running conversion of a Track to a WAV ringtone and its MediaStore registration. It
opens the exact Track Location and releases its Playable Item when the job ends.
_Avoid_: ringtone task, sound conversion

**Ringtone Request**:
A concrete Engine Track Location (not a Playlist row URI) plus the requested duration.
_Avoid_: ringtone source, ringtone parameters

**Share**:
A request sending a text link to the Track source through the system chooser.
_Avoid_: send (reserved for file content), link share

**Send**:
A request sending the Track's file content through the system chooser.
_Avoid_: share (reserved for text links), export

**Share Request**:
The wrapped intent for a Share.
_Avoid_: share intent, social action

**Send Request**:
The wrapped intent for a Send.
_Avoid_: send intent, file share

**Plugin Catalog**:
The display-oriented projection of engine plugins exposed by the Plugins Port.
_Avoid_: plugin list, plugin registry

**Plugin Descriptor**:
One row of the Plugin Catalog: a display type and description.
_Avoid_: plugin entry, plugin info

**Plugins Port**:
The non-exported contract serving the Plugin Catalog.
_Avoid_: plugin provider, plugin API

**External Action Request**:
A zero-UI request for storage access, persistent storage, power-management setup or
runtime permissions.
_Avoid_: permission intent, system action

**Permission Broker**:
The zero-UI activity running an External Action Request and finishing with the system
result.
_Avoid_: permission activity, helper activity
