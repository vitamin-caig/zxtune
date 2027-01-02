# Preferences & Settings

The durable typed preference store, its cross-process Port, the settings catalogue and
the Engine Options bridge.

## Language

**Preference**:
A typed value identified by a stable key and persisted across app runs.
_Avoid_: setting, option, config value

**Preference Key**:
The stable string identity of a Preference.
_Avoid_: name, id, setting key

**Preference Value**:
A Boolean, Int, Long or String stored for a Preference Key.
_Avoid_: setting value, option value

**Preference Store**:
The single default durable key/value map behind the Preferences Port and settings
catalogue.
_Avoid_: SharedPreferences (implementation detail), config store

**Preference Port**:
The cross-process contract for get, list, put, delete and per-key change notification.
_Avoid_: provider, settings API

**Preference Snapshot**:
A read-only Bundle of one or more Preference Values at one moment.
_Avoid_: dump, cache

**Preference DataStore**:
The AndroidX `PreferenceDataStore` adapter with a write-through snapshot cache.
_Avoid_: settings store, preference provider

**Feature Preference**:
A Preference whose key and meaning are owned by a feature context, not by Preferences.
_Avoid_: app setting, global preference

**Watched Preference**:
A Preference whose value is re-read when its key changes.
_Avoid_: observable setting, listener

**Settings Catalogue**:
The XML-defined user-facing preference screens, defaults and sub-screens.
_Avoid_: preference registry, settings schema

**Engine Options Bridge**:
The async, per-key one-way forwarding of `zxtune.*` Preferences into the Engine's global
Options; key deletions are not forwarded. Forwarding uses the synchronized options accessor,
so individual writes are atomic, but a sequence of writes is not atomic as a batch.
_Avoid_: engine settings, native prefs

**Preference Notification**:
A per-key change signal published as a content URI.
_Avoid_: change event, update broadcast
