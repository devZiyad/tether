# ADR 0003: The registry schema lives in the app repo; registry CI uses a pinned tag

- Status: accepted
- Date: 2026-12-20
- Phase: 1

## Context

The app parses registry profiles, and the registry repo (`tether-registry`) must reject invalid ones in CI.
Both need the same schema and the same semantic rules (for example, a profile's `gameId` equals its file name,
and no identity such as a ROM hash is claimed by two profiles). Keeping a copy in each repo invites drift.

## Decision

1. **One home:** the JSON Schema (draft 2020-12) and the validator live in this repo, module
   `:registry-schema`. `tether-registry` contains no schema.
2. **Registry CI checks out `devZiyad/tether` at a pinned tag** (`TETHER_REF` in
   `tether-registry/.github/workflows/validate.yml`) and runs
   `./gradlew :registry-schema:run --args="validate <games dir>"` (exit 0 valid, 1 invalid, 2 usage error;
   invalid profiles are reported as GitHub annotations).
3. **Bumping the pin is a deliberate commit** in the registry repo (`chore(ci): pin tether validator to vX.Y.Z`),
   never automatic. A schema change in this repo therefore cannot silently change what the registry accepts.
4. The app only trusts what it can parse: the registry client skips a profile it cannot read and keeps the rest,
   and a failed download keeps the previous registry.

## Consequences

- A schema change takes two steps: a change and a tag here, then a pin bump there.
- Until a tag containing the validator exists (the first is `v0.2.0`, cut when Phase 1 is merged), the registry
  workflow cannot run. Phase 0's `v0.1.0` has no validator.
- Contributors can validate locally with the same command, using a checkout of this repo next to theirs.
