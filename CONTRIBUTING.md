# Contributing to Tether

Thanks for helping. Please read [`docs/SPEC.md`](docs/SPEC.md) first; it is the source of truth for scope
and architecture. Work is organised in phases, and changes outside the current phase are likely to be
declined.

## Clone both repositories side by side

The app expects the registry repo next to it:

```
workspace/
├── tether/
└── tether-registry/
```

```sh
git clone https://github.com/devZiyad/tether.git
git clone https://github.com/devZiyad/tether-registry.git
```

Runner profiles, game profiles and transforms are contributed to `tether-registry`; app and SDK changes go to `tether`.

The registry's JSON Schema and validator are owned by **this** repo (`registry-schema`) and there is no copy in
`tether-registry`. The registry's CI checks out this repo at a **pinned tag** (`TETHER_REF` in its
`.github/workflows/validate.yml`). After a schema change here, a new tag is cut, and the registry bumps the pin in a
separate, deliberate commit.

Regular expressions in runner profiles are RE2 (no backreferences or lookaround) so a profile can never hang the app;
the validator rejects anything else (ADR 0004). The app bundles a registry built from the commit in
`registry-pin.txt`; after the registry changes, regenerate it with `build-index` (see the ADR) or CI fails.

Android 10 (API 29) is the minimum, and scoped storage differs from Android 11+. Code in the JVM modules must not use
Java APIs newer than Android 10 offers (`./gradlew check` has a guard for the common ones), and storage-related
changes should be run as instrumented tests on API 29 and on a current device.

## Developer Certificate of Origin (DCO)

There is **no CLA**. Contributors keep their copyright. Instead, every commit must be signed off to certify
the [Developer Certificate of Origin](https://developercertificate.org/):

```sh
git commit -s -m "feat(sync): add base-hash conflict detection"
```

This appends a `Signed-off-by: Your Name <you@example.com>` line, using your `user.name` and `user.email`.
Forgot it? `git commit --amend -s` (last commit) or `git rebase --signoff <base>` (several).
Commits without a sign-off cannot be merged.

## Commits and branches

- [Conventional Commits](https://www.conventionalcommits.org/): `feat(scope):`, `fix(scope):`, `test:`,
  `docs:`, `chore(build):`, `refactor:`.
- Small, atomic commits: each one builds and passes tests.
- One branch per phase (`phase-1-save-library`, ...); `main` only receives finished phases.

## Code quality

Before opening a PR, `./gradlew build` must pass. It runs the compiler, ktlint, detekt, the SPDX header
check and unit tests.

### Version

`version.txt` holds the app's version and nothing else does. The build makes the version code from it
(`major * 10000 + minor * 100 + patch`, so `0.4.2` is `402`; minor and patch stay below 100). A release tag is `v` plus
that version: CI and the `pre-push` hook refuse any other `v*` tag.

### Git hooks

The repository ships two hooks in `.githooks/`:

- `pre-commit` runs `./gradlew ktlintCheck detekt` (the fast checks) and blocks the commit if either fails. Run
  `./gradlew ktlintFormat` first to fix formatting.
- `pre-push` runs `./gradlew build --stacktrace` (everything, including the tests) and aborts the push if it fails, so a
  broken commit never reaches the remote. A pushed `v*` tag must also match `version.txt` (see below).

Git does not enable hooks from a clone by itself; turn them on once:

```sh
git config core.hooksPath .githooks
```

Skip them for a single commit or push with `--no-verify` (CI still runs on the pushed branch).

- Kotlin official style (`.editorconfig` is authoritative).
- Domain logic lives in pure Kotlin modules with unit tests; keep Android-specific code thin.
- Public APIs (`/sdk`, `Backend`, transform ABI) need KDoc and a doc in `docs/`.
- Significant decisions are recorded as ADRs in `docs/adr/`.

## Licensing rules

- Every source file starts with an SPDX header: `// SPDX-License-Identifier: GPL-3.0-or-later`
  (`MPL-2.0` inside `/sdk` and `/sdk-sample`). The build fails without it.
- Adding a dependency: check its license (Apache-2.0, MIT, BSD and MPL-2.0 are fine; reject anything
  GPL-incompatible or non-free) and record it in [`docs/dependencies.md`](docs/dependencies.md) in the same PR.

## Test data and secrets

Never commit secrets, keystores, `local.properties`, credentials or real user saves. Test fixtures must be
synthetic.
