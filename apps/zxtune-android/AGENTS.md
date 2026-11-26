# zxtune-android

Android frontend for ZXTune. The native engine builds from C++ in `zxtune/src/main/jni/`
via repo-root GNU make, NOT Android Gradle.

# Docs

- [Architecture](docs/architecture.md) — read when changing repository layout or a bounded
  context; invariant and glossary updates are mandatory.
- [Build](docs/build.md) — read before any Gradle/native build, test run, R8 report or
  publishing.
- [Conventions](docs/conventions.md) — read before Kotlin/Java changes or commits.
- [Context map](docs/CONTEXT-MAP.md) — read when changing a domain context.

# Commands

- Unit tests: `./gradlew zxtune:testFatMinsdk16DevelopUnitTest --tests <FqTestClass>`
- Lint: `./gradlew lintFatMinsdk16Develop`
