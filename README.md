# Tether

Tether is an open-source Android app that handles **saves, playtime and achievements** for games on Android
handhelds: emulators, native/recompiled ports, and games that also exist on Steam. Game knowledge (save
locations, formats, transforms) lives in a separate community registry; the app never hard-codes a game, and runner-specific save layouts are data too (runner profiles).

> **Status: Phase 3 (Steam) in progress; the latest release is v0.3.1.** The app can scan granted save folders,
> list games, snapshot and restore their saves locally, and sync them between devices through a WebDAV server you
> run (see [`docs/sync.md`](docs/sync.md)). Steam Cloud sync and presence are built and tested against fakes on the
> `phase-3-steam` branch, but cannot sign in to Steam yet (see [`docs/steam.md`](docs/steam.md), including the notice
> about using an unofficial client). Transforms and the SDK come in later phases.
> The full specification is in [`docs/SPEC.md`](docs/SPEC.md); progress is tracked in
> [`docs/PROGRESS.md`](docs/PROGRESS.md).

## Repositories

Tether is split over two repositories that **must be cloned side by side**:

```
workspace/
├── tether/            # this repo: Android app + SDK
└── tether-registry/   # community runner/game profiles and transforms
```

The registry's JSON Schema and validator live in **this** repo (`registry-schema`). The registry repo's CI runs
them from a pinned tag of this repo, bumped deliberately (see ADR 0003). The registry bundled in the app is generated from a pinned registry commit
(`registry-pin.txt`) and CI fails if it drifts (see ADR 0004).

```sh
git clone https://github.com/devZiyad/tether.git
git clone https://github.com/devZiyad/tether-registry.git
```

## Building

Requirements:

- JDK 17 (the Gradle daemon is pinned to 17 in `gradle/gradle-daemon-jvm.properties`)
- Android SDK with platform `android-37.2` and build-tools (`ANDROID_HOME` set, or `sdk.dir` in `local.properties`)

```sh
./gradlew build        # compile, ktlint, detekt, SPDX header check, unit tests
./gradlew :app:installDebug   # install on a connected device
```

## Modules

See SPEC section 3 for the full layout. `:transform`, `:sdk` and `:sdk-sample` are still stubs; each is filled in by
its own phase. `:backend:steam` holds the Steam logic (no Steam connection yet).

## License

- App and all `/core`, `/backend`, `/transform` modules: **GPL-3.0-or-later** ([`LICENSE`](LICENSE))
- `/sdk` and `/sdk-sample`: **MPL-2.0** ([`sdk/LICENSE`](sdk/LICENSE), [`sdk-sample/LICENSE`](sdk-sample/LICENSE))
- Registry profiles: CC-BY-SA-4.0; registry transform modules: MPL-2.0 (in `tether-registry`)

Every source file starts with an SPDX header. Contributions are accepted under the
[Developer Certificate of Origin](https://developercertificate.org/); there is no CLA.
See [`CONTRIBUTING.md`](CONTRIBUTING.md).
