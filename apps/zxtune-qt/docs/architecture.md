# zxtune-qt architecture

## General

Qt5 (`Core`, `Gui`, `Network`, `Widgets`) frontend for ZXTune. Entry point `qt_app.cpp`
(`Platform::Application`) creates the `QApplication` and sets the single-instance
dispatcher and main window.

## Asynchronous execution

### Threads

- UI (main) thread - `QCoreApplication` thread; `MainThread::IsCurrent()` is true only
  here.
- IO pool - `QThreadPool::globalInstance()`, several workers; item parsing/opening runs
  here.
- Scanner thread - `Playlist::Scanner` runs an `Async::CreateJob` coroutine off the UI
  thread. It emits `ItemFound`/`ItemsFound` with `Qt::DirectConnection`, so playlist item
  inserts happen on the scanner thread.
- Operation thread - `Playlist::Model::PerformOperation` runs an `Async::Activity` worker;
  runs are serialized per model (`WaitOperationFinish`).
- Sound backend thread - `Sound::BackendCallback` (`OnStart`, `OnFinish`, ...) runs on the
  backend's own thread.

Each `QObject` binds to one of these threads (`QObject::thread()`); UI-owned objects live
on the UI thread. `SelfThread::Execute` targets that thread.

### Dispatch helpers

`apps/zxtune-qt/supp/thread_utils.h`:

- `IOThread::Execute(obj, func, args...)` - runs on the global pool.
- `SelfThread::Execute(obj, func, args...)` - runs on `obj`'s thread: inline if already
  there, otherwise queued via `QMetaObject::invokeMethod` with `obj` as context, so a
  queued call is dropped if `obj` is destroyed first.
- `MainThread::IsCurrent()` - predicate/assertion, not a dispatch selector.

Both `Execute` forms capture a weak `QPointer` guard and skip if the receiver dies first.
`func` is a member-function pointer (invoked on the guard's object) or a static/free
`R (*)(QPointer<S>, ...)` receiving the guard first. Arguments convert to `func`'s
parameter types at bind time.

### Rules

- Do not capture raw `this` into a pool task. Dispatch with
  `IOThread::Execute(this, &Class::Method, args...)`; the guard is created at the call
  site while the object is alive.
- When a worker blocks (parses/opens) then re-dispatches to the object's thread, make it a
  static function taking the guard explicitly and reuse it:

  ```cpp
  static void LoadItem(QPointer<Class> self, ...)
  {
    // blocking work
    SelfThread::Execute(self, &Class::Apply, ...);
  }
  IOThread::Execute(this, &Class::LoadItem, ...);
  ```

A receiver alive at entry can die while the worker runs; the bind-time guard is checked
again on the trailing dispatch. Never rebuild a guard from a raw pointer mid-work.
- Module parsing/opening must not run on the UI thread. `ThreadCheckingService` enforces
  this with `Require(!MainThread::IsCurrent())`.
- Model notifications (resets, row changes) are marshalled with `SelfThread::Execute` so
  they run on the model's thread.

### Key files

- `apps/zxtune-qt/supp/thread_utils.h` - dispatch helpers.
- `apps/zxtune-qt/playlist/supp/model.cpp` - per-model storage lock (`SyncAccess`),
  `ChangeModel`, `WaitOperationFinish`.
- `apps/zxtune-qt/playlist/supp/data_provider.cpp` - `ThreadCheckingService`.
- `apps/zxtune-qt/playlist/supp/scanner.cpp`,
  `apps/zxtune-qt/supp/playback_supp.cpp` - scanner and backend callback threads.

## Tracking tooltip

`ui/controls/status_control.cpp` uses live track state to highlight the playing row on hover.
A shared `TrackPresentation` keeps the holder alive while `GetPattern` runs on the IO pool.
The UI thread caches one pattern and accepts results only for its pending presentation and
pattern index. Stop clears the cache and pending request but preserves hover across track
switches. The tooltip stays hidden until both live track state and nonempty text are available.

## Build

Built by repo-wide GNU make from `apps/zxtune-qt/Makefile`; binary `zxtune-qt`.
`make/qt.mak` generates Qt glue into `objects_dir/.qt` - do not edit it:

- `ui_files` (`*.ui`) -> `*.ui.h` via `uic`
- `moc_files` (`Q_OBJECT` sources) -> `*.moc.cpp` via `moc`
- `qrc_files` (`*.qrc`) -> `*.qrc.cpp` via `rcc`

A subdirectory `Makefile` (`ui/`, `playlist/*/`, `update/`) adds that directory as a
library via `ui_files`/`moc_files`/`ts_files`.

Build-time `gui_theme` (`default` or `restorer`, default `restorer`) is embedded as the
`theme` Qt resource (`res/theme_$(gui_theme)`, `-DGUI_THEME=`). Translations: per-library
`ts_files` (`*.ts`) -> `.qm` via `lrelease` (`make/l10n*.mak`), embedded into the binary;
`l10n/` sources are a non-goal per `.agents/docs/architecture.md`.

## Layout

- `apps/zxtune-qt/` - `qt_app.cpp` (entry), `singlemode.*`, `parameters.h`, `urls.h`
- `apps/zxtune-qt/supp/` - app services: `options` (settings), `playback_supp`,
  `thread_utils`
- `apps/zxtune-qt/ui/` - widgets/dialogs: `controls`, `conversion`, `desktop`,
  `informational`, `preferences`, `tools`, plus `mainwindow`, `state`, `styles`
- `apps/zxtune-qt/playlist/` - playlist subsystem (`supp`, `io`, `ui`)
- `apps/zxtune-qt/update/` - self-update check
- `apps/zxtune-qt/res/` - GUI themes; `apps/zxtune-qt/dist/` - packaging
  (arch/debian/linux/rpm/macos)

## Settings

Persistent settings use `Parameters::ZXTuneQT` (prefix `zxtune-qt`): `parameters.h`,
`ui/parameters.h`, `update/parameters.h`. `GlobalOptions::Instance()` (`supp/options`) is
the process-wide container. `SINGLE_INSTANCE` toggles single-instance mode
(`singlemode.*`). Site/help/bugreport/update-feed URLs are in `urls.h`.
