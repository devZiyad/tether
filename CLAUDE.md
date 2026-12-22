# CLAUDE.md — Tether

Tether is an open-source Android app that handles saves and playtime for games on Android handhelds (emulators, native/recompiled ports, games also on Steam). Achievements are planned for later. Full specification: **`docs/SPEC.md`** — read it before starting any work, and treat it as the source of truth.

## Repositories

- **This repo (`tether`)**: the Android app + SDK.
- **Registry repo**: `../tether-registry` (community game profiles and transforms). It is a separate Git repo with its own commits, branches and `CLAUDE.md`-style rules below. The JSON Schema and validator live **only in this repo** (`/registry-schema`); the registry's CI checks out this repo at a **pinned tag** to run them, and bumping that pin is a deliberate commit in the registry repo (ADR 0003).

## Working rules

- Work **one phase at a time**, in order (see SPEC section 5). Within a phase, break work into small tasks and finish each before starting the next. Track tasks in `docs/PROGRESS.md`.
- **Before running any command that installs software, touches files outside these two repos, uses the network beyond Gradle/dependency resolution, or deletes anything: say what it will do and wait for my approval.** Routine `./gradlew` builds, tests and lint inside the repo are fine without asking.
- **Never edit files with python, sed, shell heredocs (`cat <<EOF >> file`, `echo >>`) or other scripts. Use the Edit/Write tools only. No exceptions for docs.**
- **Never pipe a build or test command through `tail`, `grep`, `head` or similar before `&&` or before reading its exit code: the pipe's exit status hides the build's.** Run `./gradlew ...` on its own, or redirect its output to a file and check `$?`.
- **Instrumented tests on my phone uninstall Tether and wipe its data. Warn me and wait for my OK before running them on the phone; prefer the emulator.**
- Don't add features beyond the current phase. If the spec is unclear or something seems missing, ask instead of guessing.
- Fix bugs you find even if the spec doesn't mention them.
- Don't invent game save formats, hashes or registry data. Mark examples clearly as examples.
- Never use real user saves, credentials or Steam/RA accounts in tests; fixtures must be synthetic.
- **No device serials, real server addresses, account names or personal paths in docs, tests or commit messages.** Use placeholders ("the S23", `192.168.50.10`, `example-account`, `~/…`).

## Git

- Default branch `main`. One branch per phase: `phase-0-foundations`, `phase-1-save-library`, `phase-2-sync`, `phase-3-steam`, `phase-4-transforms`, `phase-5-sdk`.
- Merge to `main` only when the phase's acceptance criteria (SPEC section 5) pass, then tag `v0.N.0`.
- **Conventional Commits**: `feat(sync): add base-hash conflict detection`, `fix(storage): …`, `test(…)`, `docs(…)`, `chore(build): …`, `refactor(…)`.
- Every commit uses DCO sign-off: `git commit -s`.
- Merges to `main` use `git merge --no-ff --signoff` (a merge commit with a DCO sign-off), never `-S` (that is GPG signing, a different thing).
- Small, atomic commits: each one builds and passes tests. No "WIP" / "misc fixes" commits on `main`.
- Never commit secrets, keystores, `local.properties`, credentials or real saves.
- Don't push, force-push, rewrite published history or create releases without asking me first.
- Update `CHANGELOG.md` (Keep a Changelog format) at the end of each phase.

## Licensing (decided — see SPEC section 9)

- App and all `/core`, `/backend`, `/transform` modules: **GPL-3.0-or-later**
- `/sdk` and `/sdk-sample`: **MPL-2.0**; so are the planned stage 2 libraries, which can't include GPL code
- Registry profiles (JSON data): **CC0-1.0**, so only CC0 or public-domain data may be copied in; registry transform modules: **MPL-2.0**
- Every source file starts with an SPDX header, e.g. `// SPDX-License-Identifier: GPL-3.0-or-later`.
- Before adding any dependency, check its license is compatible (Apache-2.0, MIT, BSD, MPL-2.0 are fine) and record it in `docs/dependencies.md`. Ask me before adding anything with an unusual license.

## Project defaults

- Package / applicationId: `io.github.devziyad.tether`
- Kotlin, Jetpack Compose (Material 3), Gradle Kotlin DSL with version catalog, Hilt, Room, WorkManager. Min SDK 29.
- Module layout as in SPEC section 3.

## Code quality

- Kotlin official style; `ktlint` and `detekt` clean before each commit.
- Domain logic in pure Kotlin modules with unit tests; Android-specific code kept thin.
- Public APIs (`/sdk`, `Backend`, transform ABI) documented with KDoc and a doc in `/docs`.
- Record significant decisions as ADRs in `docs/adr/`.

## Definition of done (per task)

Builds, lints clean, tests added and passing, committed with a signed-off Conventional Commit message, relevant docs updated, `docs/PROGRESS.md` updated.

## Emulator rules

- Always run the emulator headless with software rendering, never with host GPU:
  `emulator -avd <name> -no-window -gpu swiftshader_indirect -memory 2048 -no-snapshot -no-audio`
- Never run the emulator and a full `./gradlew build` at the same time.
- Shut the emulator down (`adb emu kill`) as soon as instrumented tests finish.
- If the emulator or a build hangs, stop and report; don't retry in a loop.
