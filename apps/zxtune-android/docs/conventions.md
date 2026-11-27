# zxtune-android conventions

- New code is Kotlin; legacy `.java` files keep their style.
- `.editorconfig` defines IDE style. Spotless checks only Kotlin files changed vs HEAD,
  with a 100-column limit. Run `make spotlessCheck` after Kotlin changes;
  `make spotlessApply` fixes what ktlint can format automatically.
- Kotlin logs via `app.zxtune.Logger` (`Logger(tag).d { ... }` / `.w(error) { ... }`);
  touched legacy code keeps `app.zxtune.Log`. Never use `android.util.Log`.
- App-directory commits start with `zxtune-android:`.
