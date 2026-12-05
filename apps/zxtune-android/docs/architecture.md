# zxtune-android architecture

## Repository layout

- `zxtune/` - the only Gradle module (`app.zxtune`)
  - `zxtune/src/main/java/` - Kotlin + legacy Java
  - `zxtune/src/main/jni/` - C++ JNI layer; uses repo-wide `make`, not CMake
  - `zxtune/src/main/aidl/`, `res/`, `AndroidManifest.xml`
  - `zxtune/src/test/` - Robolectric JVM unit tests
  - `zxtune/src/jniTest/` - host JNI test suite, run via `test<Variant>JniTests` aliases
  - `zxtune/src/androidTest/` - on-device instrumented tests (device + real native libs)
  - `zxtune/src/fdroid/` - flavor-specific resources
- Shared Gradle logic: `make/android/{project,android,nativelibs,r8report}.gradle` - read
  before changing build config.
- `Makefile` proxies every target to `./gradlew` (`make foo` == `./gradlew foo`).
- `docs/CONTEXT-MAP.md` - domain model, bounded contexts, ports and per-context docs under
  `docs/contexts/`.
- A change to a context's responsibilities, language, owned state, Ports, invariants or
  relationships MUST update its `docs/contexts/<context>/{CONTEXT,GLOSSARY}.md` and both
  `GLOSSARY-MAP.md`/`docs/CONTEXT-MAP.md` in the same change.
