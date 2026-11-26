# Telemetry

Owns the app's best-effort event and trace pipeline: the in-process facade, event
encoding, the internal analytics process, online dispatch and the in-memory offline
buffer. It records what other contexts did; owns no domain state.

Paths are relative to `apps/zxtune-android/zxtune/src/main/java/app/zxtune/`.

## Responsibilities

Owns the Telemetry facade and typed helpers, event taxonomy, URL encoding, Analytics Port,
online/offline dispatch and flush, system/configuration snapshots and telemetry identity,
detailed below.

Not responsibilities: the business events themselves (feature contexts), log storage or
crash reporting (currently absent), HTTP transfer policy (Remote Catalogs' `fs/http`),
network monitoring (shared `net` utility), UI presentation.

## Model

### Facade and sink

- The in-process facade holds a nullable sink and no-ops until initialization installs the
  internal sink (`analytics/Analytics.kt`).
- Application initialization calls Telemetry initialization in every process that
  initializes the app, except under Robolectric (`MainApplication.java`).
- Typed helpers cover UI actions, Browser actions, social actions, Playlist actions, VFS
  actions, play completion, no-track-found, DB metrics and generic key/value events
  (`analytics/Analytics.kt`).
- Traces are specialized timed sequences. Callers explicitly begin, checkpoint and end a
  method or stage (`analytics/Analytics.kt`).
- The sink is the internal event boundary (`analytics/Sink.kt`); the internal sink
  converts each event to a URL and pushes it through the client endpoint
  (`analytics/InternalSink.kt`).
- `logException` is a no-op, so logging exceptions are not reported through Telemetry
  today (`analytics/InternalSink.kt`).

### Event encoding

- An event URL is `<type>?ts=<seconds>&<params>`; parameters are URI-encoded
  (`analytics/internal/UrlsBuilder.kt`).
- Empty strings and the default long `-1` are omitted
  (`analytics/internal/UrlsBuilder.kt`).
- URIs are sanitized: no scheme becomes `root`, `file` becomes `file`, `content` keeps
  only scheme and authority, other schemes keep the full URI
  (`analytics/internal/UrlsBuilder.kt`).
- Event types and parameters are encoded as opaque strings; there is no schema version or
  central event registry.
- Social events accept an `app` argument but the internal sink does not serialize it
  (`analytics/InternalSink.kt`).

### Analytics Port and dispatcher

- The client has ten permits and one IO lane. If all permits are busy it drops the event
  (`analytics/internal/ProviderClient.kt`).
- It pushes through `content://${applicationId}.analytics.internal` with method `push`
  (`analytics/internal/Provider.kt`).
- The provider runs in `:analytics`, is non-exported, initializes the app, telemetry
  identity and API authorization, creates the dispatcher, and emits system info, system
  configuration and first-run events (`analytics/internal/Provider.kt`,
  `apps/zxtune-android/zxtune/src/main/AndroidManifest.xml`).
- The dispatcher sends online through the network sink; an IO failure switches to the
  offline buffer (`analytics/internal/Dispatcher.kt`, `analytics/internal/NetworkSink.kt`).
- The failed event is not requeued; only subsequent events are buffered
  (`analytics/internal/Dispatcher.kt`).
- Network changes drive online/offline switching and a retry countdown
  (`analytics/internal/Dispatcher.kt`).
- The offline buffer holds up to 100 blocks of 1,000 URLs (100,000 nominal events), drops
  the oldest blocks when full, emits a `stat/offline` diagnostic, and appends `rts` on
  resend (`analytics/internal/Dispatcher.kt`).
- The `lost` counter is cumulative but is subtracted from the size on every trim; the
  accounting needs verification before loss metrics are trusted
  (`analytics/internal/Dispatcher.kt`).
- Delivery requires HTTP 200 and same-origin redirects; the endpoint is built from
  `API_ROOT` (`fs/api/Api.kt`).

### Identity and snapshots

- Telemetry identity is a stable ID stored in the separate `auth` SharedPreferences file,
  derived from `ANDROID_ID` on first use (`auth/Auth.kt`).
- Authorization is Basic auth using that identifier and an empty password
  (`fs/api/Api.kt`).
- The provider snapshots product, device, CPU, OS and sample-rate data, locale, display
  metrics and doze state, and reports a first-run event when the identity was just
  created (`analytics/internal/Provider.kt`).

## Entities

DDD-lite: no domain aggregate.

- Aggregate root: none.
- Entity: **Offline Buffer** — the process-scoped in-memory event queue.
- Value objects: **Telemetry Event**, **Event Type**, **Event Parameter**, **Telemetry
  Trace**, **System Snapshot**, **Telemetry Identity**.
- Components, not aggregates: **Telemetry Client**, **Analytics Port**, **Dispatcher**.
- Operations, not aggregates: Emit, Encode, Push, Buffer, Flush.

## Owned state

- Durable: the Telemetry Identity in `auth` preferences; no telemetry event data.
- In-memory: facade sink, dispatcher mode and retry countdown, offline buffer, provider
  scope.
- Not owned here: domain events, log files, crash reports, network state, user profile.

## Invariants

- Telemetry is best-effort; there is no durable delivery guarantee.
- Events are lost if telemetry is not initialized, the client is busy, or the online push
  fails.
- The offline buffer survives only while the `:analytics` process lives.
- The buffer is bounded and sheds the oldest events; loss is reported on flush.

## Ports

- **Analytics Port**: `content://${applicationId}.analytics.internal`, owner Telemetry,
  process `:analytics`, non-exported, method `push`.
- **Telemetry Endpoint**: `${API_ROOT}/events/<event-url>`, external HTTPS, Basic auth.
- No other IPC surface.

## Code map

- `analytics/Analytics.kt`, `analytics/Sink.kt`, `analytics/InternalSink.kt` — facade,
  taxonomy and encoding.
- `analytics/internal/Provider.kt`, `ProviderClient.kt` — Analytics Port and client.
- `analytics/internal/Dispatcher.kt`, `NetworkSink.kt`, `UrlsSink.kt` — delivery and
  offline buffer.
- `analytics/internal/UrlsBuilder.kt` — event URL encoding.
- `analytics/internal/Factory.kt` — client endpoint selection.
- `auth/Auth.kt`, `fs/api/Api.kt`, `net/NetworkManager.kt` — identity, endpoint and
  network state.
- `MainApplication.java` — app-process initialization.
- `apps/zxtune-android/zxtune/src/main/AndroidManifest.xml` — analytics provider.

## Seams and simplification candidates

| # | Candidate | Impact | Effort | Risk |
| --- | --- | --- | --- | --- |
| 1 | Persist the offline buffer and define delivery/loss guarantees across process death. | Medium | Medium | Low |
| 2 | Requeue the event that triggers an online failure instead of dropping it. | Medium | Low | Low |
| 3 | Fix offline buffer accounting and test the bounded/drop policy. | Medium | Low | Low |
| 4 | Make `logException` a real crash-reporting path or remove it. | Medium | Low | Low |
| 5 | Replace opaque event strings with a versioned event schema and generated encoders. | High | Medium | Medium |
| 6 | Serialize or remove the unused social-event `app` argument. | Low | Low | Low |
| 7 | Separate the event taxonomy from the transport facade. | Medium | Medium | Low |
| 8 | Define one retry/backoff policy and reuse the shared HTTP layer. | Medium | Medium | Low |
| 9 | Document and test URI sanitization for every scheme used by events. | Medium | Low | Low |
| 10 | Collect traces and system snapshots through one pipeline with explicit, configurable sampling and snapshot frequency. | Low | Medium | Low |
| 11 | Choose the identity basis (device/install/user) and stability across reinstall or reset. | Medium | Low | Low |

## Related contexts

- UI Shell — UI, Browser and social events.
- Playback — play-complete events and traces.
- Playlist — Playlist action events.
- VFS & Browsing — VFS fetch/fallback events and DB metrics.
- Remote Catalogs — VFS/cache events.
- Cover Art — image-load events via Media & OS Integration.
- Media & OS Integration — image-load and system events.
- Preferences & Settings — analytics identity is separate from app preferences.
- System Services — import and ringtone social events.

## Glossary

See `GLOSSARY.md`.
