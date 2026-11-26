# Telemetry

The best-effort event and trace pipeline: in-process facade, URL encoding, dispatch and
the in-memory offline buffer.

## Language

**Telemetry**:
The app's best-effort event and trace pipeline, from in-process emission to the external
endpoint.
_Avoid_: analytics (when meaning the context)

**Telemetry Event**:
A typed occurrence or measurement encoded as a telemetry URL.
_Avoid_: analytics hit, log line

**Event Type**:
The stable string prefix identifying what a Telemetry Event represents.
_Avoid_: event name, category

**Event Parameter**:
A key/value attached to a Telemetry Event.
_Avoid_: property, argument, field

**Telemetry Trace**:
A timed sequence of checkpoints emitted as a Telemetry Event.
_Avoid_: timing log, profile

**Telemetry Client**:
The in-process facade accepting events and forwarding them to the Analytics Port.
_Avoid_: Analytics object, event sender

**Analytics Port**:
The non-exported content-provider contract carrying events into `:analytics`.
_Avoid_: analytics provider, event API

**Telemetry Provider**:
The `:analytics` process component owning the Dispatcher and sending initial snapshots.
_Avoid_: analytics service, backend

**Dispatcher**:
The online/offline delivery switch in front of the telemetry endpoint.
_Avoid_: sender, network client

**Offline Buffer**:
The bounded in-memory queue of Telemetry Events waiting for network recovery.
_Avoid_: retry queue, persistent queue

**Telemetry Identity**:
The stable identifier used to authorize event delivery.
_Avoid_: user id, analytics id, account

**System Snapshot**:
The product, OS, CPU, locale, display and power data sent when the provider starts.
_Avoid_: system info, device info

**Telemetry Endpoint**:
The external `${API_ROOT}/events/` service accepting encoded events.
_Avoid_: analytics server, collector
