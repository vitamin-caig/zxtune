# zxtune-android build

## Build prerequisites (required for ANY invocation)

`gradle.properties` is committed with `android.useAndroidX=true` plus the AGP 9
compatibility opt-outs; keep local overrides only if needed. The one local, never-committed
file required before Gradle can configure is `local.properties`, loaded at configuration
time; absence fails every task with `...(No such file or directory)`. Keys:

- `sdk.dir`, `ndk.version` (matching NDK required)
- `api.root`, `cdn.root`, `proxy.root` - emitted as `BuildConfig` strings and referenced
  unconditionally by `zxtune/src/main/java/app/zxtune/fs/api/{Api,Cdn,Proxy}.kt`;
  compilation FAILS without them. Any URL works for compiling/tests; real values point at
  the deployed backend.
- Signing passwords for `develop`/`release`/store variants: `key.store.password`,
  `key.release.password` (fallback `key.alias.password`), `key.upload_google.password`,
  `key.upload_rustore.password`, `key.fdroid.password` (keystore file
  `make/android/keystore` IS committed).
- ABI filters per packaging flavor: `flavors.fat.abifilters`, `flavors.thin.abifilters`
  (AAB/google+rustore), `flavors.splitted.abifilters`; empty filters silently disable the
  flavor.
- Optional: `key.modarchive`, `build.jni.max_linkers`, `build.jni.output`
  (`all`/`error`/`none`, default `all`), `cdn.root`/`proxy.root`/`api.root` overrides.
- The machine's `variables.mak` at the repo root defines `android.ndk` (the NDK root used
  by the C++ make build).

## Variants and flavors

Two flavor dimensions (see `nativelibs.gradle`):
- `packaging`: `fat` (single APK), `splitted` (per-ABI APKs), `google`/`rustore` (AAB),
  `fdroid` (applicationIdSuffix `fdroid`)
- `api`: `minsdk16`, `minsdk28`

Only `minsdk16` variants exist for APK flavors; `minsdk28` only for AAB flavors (not
rustore). `develop` build type is only enabled for `fat`. Full variant name, e.g.
`fatMinsdk16Develop`.

## Commands

- Unit tests (no device, native build, or signing):
  `./gradlew zxtune:testFatMinsdk16DevelopUnitTest --tests <FqTestClass>` (or `.method`).
  - Fragment tests (`ui/browser/BrowserFragmentTest`, `ui/playlist/PlaylistFragmentTest`)
    MUST run under `Develop` - the `fragment-testing-manifest` dependency is
    `developImplementation` only and the merged manifest breaks under Debug.
  - Robolectric `sdk=28` is pinned via `zxtune/src/test/resources/robolectric.properties`.
- Host JNI tests (Linux): `./gradlew zxtune:testFatMinsdk16DevelopJniTests`.
  The per-variant aliases exist when `zxtune/src/jniTest/` exists. They run the `jniTest`
  suite in a separate JVM and build host libraries via `zxtune:hostJni`. To filter by
  class, use `./gradlew zxtune:testJniTestHostFatMinsdk16DevelopTestSuite --tests <FqTestClass>`.
- Native JNI fault tests (Linux, C++20 compiler and JDK headers): from the app directory, run
  `timeout 60s make -C zxtune/src/main/jni/test check`. Set `JAVA_HOME` or pass
  `jdk.include=/path/to/jdk/include`. This standalone check injects failures in JNI array copies
  and the analyzer. It does not require Gradle, the Android SDK or a device.
- All unit tests for a variant: `...testFatMinsdk16DevelopUnitTest`; no build-type
  aggregate task.
- On-device tests require an emulator/device:
  `./gradlew zxtune:connectedFatMinsdk16DebugAndroidTest` - requires a full native build.
  To run the JNI smoke test against minified `develop`, use a device without a conflicting
  ZXTune install:

  ```sh
  ./gradlew -PdevelopInstrumentation=true zxtune:connectedFatMinsdk16DevelopAndroidTest \
    -Pandroid.testInstrumentationRunnerArguments.class=app.zxtune.core.jni.NativeLibrarySmokeTest
  ```

  Check that the device report shows one passed test. Keep the class filter: the audio drain
  tests call app methods that R8 removes in Develop. The opt-in keeps minSdk 16. Without it,
  Debug remains the instrumented build type. Both modes write the Develop APK to the same
  path. Run `./gradlew zxtune:assembleFatMinsdk16Develop` without the property to rebuild it
  with the normal R8 rules before distributing it.
- Lint: `./gradlew lintFatMinsdk16Develop`; failures do not abort
  (`lintOptions { abortOnError = false }`).

## R8 removal report

`release` and `develop` both run R8. AGP writes `mapping.txt` / `usage.txt` / `seeds.txt`
per variant under `pkg/zxtune/outputs/mapping/<variant>/`, and
`make/android/r8report.gradle` turns them into `report.txt` there, classifying every
`app.zxtune*` symbol in `usage.txt` as:

- `RETAINED` - still a member of the output class
- `INLINED` - body folded into a caller, shown in `mapping.txt` as an extra frame of the
  same output range
- `GONE` - nothing refers to it and it is absent from the output
- `both` - retained at one call site and inlined at another

`usage.txt` has no reason tags, so the verdict comes from `mapping.txt` frame groups.
Frames are recorded by name, not full signature, so a removed overload sharing a name
with a retained one is flagged as a collision instead of guessed. The summary tree also
lists retained classes that shed members as `removed: ...`, so class-level and per-member
removal read the same.

`report.txt` also carries `SUSPECT` signals about keep rules:

- App classes the keep rules (`seeds.txt`) protected in whole but the output left out -
  `@Keep` guarantees that did not hold. Only bare class entries count: `Class: <member>`
  (e.g. AGP's default `-keepclassmembers enum *`) protects one member, not the class, so
  R8 may legitimately shrink or unbox the class.
- Classes named in the merged `AndroidManifest.xml` but absent from the output: component
  classes, the application component factory, and AndroidX Startup initializers. For an
  `activity-alias`, only `android:targetActivity` is a class; `android:name` is the alias ID.
  A missing class can cause a `ClassNotFoundException` on device. The
  manifest is auto-discovered from
  `pkg/zxtune/intermediates/merged_manifests/<variant>/.../AndroidManifest.xml`; pass
  `--manifest PATH` to override. If the manifest was found, an absent section means all
  checked classes survived.
- Room database implementations (`*_Impl`) that survived but lost their no-arg
  constructor. Room resolves `<DatabaseClass>_Impl` by string and instantiates it via
  `Class.forName(...).getDeclaredConstructor().newInstance()`, so R8 cannot see the
  reference; Room's consumer rule keeps the class name but not the constructor. Once
  pruned, the `super()` chain collapses and `runInTransaction` bodies are rewritten to
  `throw null`. The `-keep class * extends androidx.room.RoomDatabase { <init>(); }` rule
  in `zxtune/proguard-rules.pro` protects it; a member-level removal in `usage.txt` is the
  only trace.

Do NOT treat a member's `:0:0` original source range in `mapping.txt` as a bug: it is
normal for bodies with no source line (compiler-synthesized `equals`/`hashCode`/
`toString`, enum `values`/`valueOf`, lambda/delegation forwarders, and R8-generated
`$$ExternalSyntheticLambda`/`$r8$lambda$`/`BUOutline`/bridges), so a healthy release has
thousands. The Room shutdown bug (`RoomDatabase.getAutoMigrations`) had the same shape,
but the sentinel cannot tell the two apart, so it is not reported.

- Runs automatically after every `minify*WithR8` (`finalizedBy`), no opt-out; prints the
  summary to stdout. It runs `r8report.py --strict`, so any `SUSPECT` signal fails the
  build - a stripped class (e.g. a Room keep rule that did not hold) is a runtime crash,
  not a warning. Fix keep rules, not the report.
- Re-run: `./gradlew zxtune:r8ReportFatMinsdk16Release` (or `...Develop`).
- Self-test: `./gradlew zxtune:r8ReportTest`, or `python3 make/android/test_r8report.py`.
  Golden fixtures cover multi-frame groups, owner-less frames, residual-signature
  comments, fields, constructors and missing seeds; live checks (when a release build
  exists) also assert every JNI-reached and manifest-referenced class survived.
- Do NOT add `-printusage`/`-printmapping`/`-printconfiguration` to
  `zxtune/proguard-rules.pro`. Duplicates there land in the module directory, where
  variants clobber each other, and AGP already emits per-variant copies.

## Native libs are the main cost driver

`assemble*` / `bundle*` / `install*` / `publish*` first run Gradle `nativeLibs`, which
invokes the repo-wide `make platform=android arch=... android.minsdk=...` build for every
configured ABI/minSdk - the whole codec stack, possibly 4 ABIs. This is slow. For pure
Kotlin/Java changes, verify with unit tests; build an APK only when native matters.

For C++ changes follow the root `AGENTS.md`; a host-only stub harness builds with plain
`make` from the repo root: `apps/zxtune-android/zxtune/src/main/jni/stub` (same sources, no
NDK).

## Versioning and publishing

- `versionCode`/`versionName` come from `git describe` via `make/version.mak` (at Gradle
  configuration time; e.g. `r5101`, `r5101-107-g9669e30d6M`). Missing git tags collapse
  the version to `develop`/0.
- Publishing tasks (`publishApkFatMinsdk16Release`, per-AAB `publishAab*Release`,
  aggregate `publicBuild`). Output locations (`pkg/`, `Builds/`) are covered in
  `.agents/docs/conventions.md`.
- `checkdeps.py` is stale: it references `publicBuildFatRelease` and
  `publicBuildWithCrashlytics`, which no longer exist in this build.
