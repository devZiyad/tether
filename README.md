# Tether

Tether is an open-source Android app that handles **saves, playtime and achievements** for games on Android
handhelds: emulators, native/recompiled ports, and games that also exist on Steam. Game knowledge (save
locations, formats, transforms) lives in a separate community registry; the app never hard-codes a game.

> **Status: Phase 0 (foundations).** The app is an empty shell. There is nothing to use yet.
> The full specification is in [`docs/SPEC.md`](docs/SPEC.md); progress is tracked in
> [`docs/PROGRESS.md`](docs/PROGRESS.md).

## Repositories

Tether is split over two repositories that **must be cloned side by side**:

```
workspace/
├── tether/            # this repo: Android app + SDK
└── tether-registry/   # community game profiles, transforms, JSON Schemas
```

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

See SPEC section 3 for the full layout. In Phase 0 only `:app`, `:core:*`, `:backend:webdav` and
`:registry-schema` exist as real modules; `:backend:steam`, `:transform`, `:sdk` and `:sdk-sample` are empty
stubs for later phases.

## License

- App and all `/core`, `/backend`, `/transform` modules: **GPL-3.0-or-later** ([`LICENSE`](LICENSE))
- `/sdk` and `/sdk-sample`: **MPL-2.0** ([`sdk/LICENSE`](sdk/LICENSE), [`sdk-sample/LICENSE`](sdk-sample/LICENSE))
- Registry profiles: CC-BY-SA-4.0; registry transform modules: MPL-2.0 (in `tether-registry`)

Every source file starts with an SPDX header. Contributions are accepted under the
[Developer Certificate of Origin](https://developercertificate.org/); there is no CLA.
See [`CONTRIBUTING.md`](CONTRIBUTING.md).
