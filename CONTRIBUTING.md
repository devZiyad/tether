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

Game profiles and transforms are contributed to `tether-registry`; app and SDK changes go to `tether`.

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
