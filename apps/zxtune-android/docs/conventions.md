# zxtune-android conventions

- New code is Kotlin; legacy `.java` files keep their style.
- Style is defined in `.editorconfig` and enforced by Spotless (`zxtune/build.gradle`).
  Run `make spotlessCheck` after Kotlin/Java changes; `make spotlessApply` auto-fixes them
  (only files changed vs HEAD, so legacy sources stay untouched).
- Kotlin logs via `app.zxtune.Logger` (`Logger(tag).d { ... }` / `.w(error) { ... }`);
  touched legacy code keeps `app.zxtune.Log`. Never use `android.util.Log`.
- App-directory commits start with `zxtune-android:`.
