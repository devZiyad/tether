# Tether

Tether is an open-source Android app that handles **saves and playtime** for games on Android
handhelds: emulators, native/recompiled ports, and games that also exist on Steam. Achievements are planned for later. Game knowledge (save
locations, formats, transforms) lives in a separate community registry; the app never hard-codes a game, and runner-specific save layouts are data too (runner profiles).

> **Early development: there is no published release yet.** The version tags mark development milestones; there is no APK
> to download. Expect bugs and changes, and keep your own backups of your saves.
>
> Phases 0 to 3 are written, but **Phase 3's presence checks are deferred**: showing on Steam what you play was never
> tried against Steam. The latest tag is v0.4.1. The app can scan granted save
> folders, list games, snapshot and restore their saves locally, and sync them between devices through a WebDAV server
> you run (see [`docs/sync.md`](docs/sync.md)). It can also sign in to Steam and sync saves with Steam Cloud, switched
> on per game. That was checked with one account and one game, so read [`docs/steam.md`](docs/steam.md) first: it has
> the notice about using an unofficial client and the list of what is not verified. Transforms and the SDK come in later phases.
>
> **Opening a game directly does not pull the newest save first.** In the background Tether only uploads: it never replaces
> a save on your device, and shows a notification when a newer one exists. Launch the game through Tether (**Play** on its
> page, or a frontend that uses Tether's sync-then-launch), or press **Sync now** before you open it. If the game may
> still be open, Tether asks you to close it first.
>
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

A debug build is a separate app, **Tether Debug** (`io.github.devziyad.tether.debug`), with its own data. It installs next
to Tether, not over it.

## Modules

See SPEC section 3 for the full layout. `:transform`, `:sdk` and `:sdk-sample` are still stubs; each is filled in by
its own phase. `:backend:steam` holds the Steam logic and its connection to Steam through JavaSteam.

## License

- App and all `/core`, `/backend`, `/transform` modules: **GPL-3.0-or-later** ([`LICENSE`](LICENSE))
- `/sdk` and `/sdk-sample`: **MPL-2.0** ([`sdk/LICENSE`](sdk/LICENSE), [`sdk-sample/LICENSE`](sdk-sample/LICENSE))
- Registry profiles: CC0-1.0 (copies published before 2026-12-23 stay under CC-BY-SA-4.0); registry transform modules:
  MPL-2.0 (in `tether-registry`)

Every source file starts with an SPDX header. Contributions are accepted under the
[Developer Certificate of Origin](https://developercertificate.org/); there is no CLA.
See [`CONTRIBUTING.md`](CONTRIBUTING.md).
