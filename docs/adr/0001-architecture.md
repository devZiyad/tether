# ADR 0001: Architecture and build foundations

- Status: accepted (point 1 amended by [ADR 0002](0002-storage-layering-and-saf.md): `:core:storage` is plain JVM)
- Date: 2026-12-20
- Phase: 0

## Context

Tether needs to sync saves safely across devices (SPEC §1–2). The riskiest logic (canonical hashing, sync
state machine, registry validation, transform verification) must be testable without an Android device, and
the licensing split (SPEC §9) differs by part: GPL-3.0-or-later for the app and core, MPL-2.0 for the SDK and its sample app.

## Decision

1. **Multi-module Gradle project** following SPEC §3. Logic lives in pure JVM modules (`:core:model`,
   `:core:sync`, `:core:registry`, `:backend:webdav`, `:registry-schema`) so it runs in plain unit tests.
   Android-specific code sits in thin Android library modules (`:core:data`, `:core:storage`,
   `:core:session`) and in `:app`. Dependencies point inward: Android modules may depend on JVM modules,
   never the reverse.
2. **Stub modules** (`:backend:steam`, `:transform`, `:sdk`, `:sdk-sample`) exist from Phase 0 with only a
   build file, so the layout matches the spec and each is filled in by its own phase.
3. **Convention plugins** in `build-logic/` (`tether.jvm-library`, `tether.android-library`,
   `tether.quality`) keep module build files short and enforce the same Kotlin/Java level, ktlint and detekt
   everywhere. All versions come from `gradle/libs.versions.toml`.
4. **Toolchain**: Kotlin 2.5.x, AGP 9.x, JDK 17 for toolchains and for the Gradle daemon
   (`gradle/gradle-daemon-jvm.properties`), min SDK 29, `compileSdk` 37.2 (current AndroidX requires ≥ 37.1),
   `targetSdk` 36. Compose, Hilt and Room (via KSP) are wired in `:app` / `:core:data`.
5. **Quality gates** run in `./gradlew build` and in CI: compiler, ktlint, detekt (stable 1.23.x), unit tests
   and an SPDX header check (GPL-3.0-or-later everywhere, MPL-2.0 under `/sdk` and `/sdk-sample`).
6. **Persistence baseline**: the Room database contains one explicitly marked placeholder entity and exports
   its schema. Phase 1 replaces it with the real schema.

## Consequences

- JVM-only modules cannot use Android APIs; anything needing them goes behind an interface implemented in an
  Android module (for example SAF access behind `core:storage`).
- Gradle must run on JDK 17 (detekt 1.23.x does not run on newer JDKs). Contributors without JDK 17
  installed need to install it; CI uses it.
- Hilt/Dagger's bundled `kotlin-metadata-jvm` lags the Kotlin release; `:app` forces it to our Kotlin
  version. Revisit when Dagger catches up.
- detekt 2.x is still alpha. Revisit when a stable 2.x supports our Kotlin version.
- The placeholder Room schema will be replaced without a migration (nothing ships before Phase 1).

## Alternatives considered

- *Single module*: simpler, but forces Android on all tests and blurs the license boundaries.
- *`buildSrc`*: slower, invalidates the whole build on change; included build `build-logic` is the current
  recommendation.
- *Older AndroidX pinned to compileSdk 36*: avoids installing a newer platform but goes stale immediately.
