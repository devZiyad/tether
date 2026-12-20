# ADR 0004: Runner layouts are registry data; all registry regexes are RE2

- Status: accepted
- Date: 2026-12-20
- Phase: 1

## Context

Tether has to work with many emulators and ports, and new ones appear all the time. The first Phase 1 scanners
hard-coded two of them (Peanuts Native and RetroArch) in Kotlin, so every new runner would have needed an app
release. A look at a real Peanuts Native "Saves folder" also showed that a layout is more than "one folder per
game": next to `<titleID>/` (the committed save) there are `<titleID>.work/` (a working copy), `<titleID>.lock`
and `<titleID>_device/` (a device-save area), and none of that can be guessed from a title ID alone.

## Decision

1. **Runner profiles are data.** `tether-registry/runners/<runnerId>.json` describes how one runner lays out its
   saves: an ordered list of rules (`ignore` / `save` / `lock`) over paths relative to the granted folder, a
   *unit* (one game's save set: key, name, identity templates), an optional default `format`, `needs: ["roms"]`
   and a `suggestedFolder`. The matcher in `:core:registry` is generic and has no knowledge of any runner. All
   hard-coded Peanuts/RetroArch logic was removed; they are the first two runner profiles. Details are in
   SPEC section 4.
2. **Folders are bound to a runner.** A granted folder has a binding: `runner:<id>`, `roms` or `other`
   (`FolderBinding`, stored as text). Runners are chosen from the registry's runner profiles. If a bound runner
   vanishes from the registry, scanning that folder is an error and its games are kept; nothing is deleted.
3. **Formats are opaque tags.** `peanuts-native` is just what that runner writes; it does not claim equivalence
   with any other emulator's switch saves. A game profile's location `format` wins over the runner's default.
4. **A game profile's `files` are diagnostics only.** The runner profile decides what is in the save set.
5. **All registry regexes use RE2/J** (`com.google.re2j:re2j`, BSD-3-Clause), never `java.util.regex` or
   `kotlin.text.Regex`. Runner-profile patterns come from community data and run on users' devices, so a hostile
   or careless pattern must not be able to hang the app through catastrophic backtracking. RE2/J guarantees
   time linear in the input. It has no backreferences or lookaround; that is the trade-off, and profiles don't
   need them. The same applies to template placeholders and to the glob matcher (globs are compiled to RE2/J).
   RE2/J supports the named-group syntax `(?<name>...)` that rules use. Patterns are limited to 400 characters.
6. **The validator rejects what the app cannot run.** `:registry-schema` validates runner profiles with JSON
   Schema and then compiles them with the very code the app uses (`CompiledRunner.compile`). A pattern RE2/J
   cannot compile, a template that uses a group no rule defines, a missing `needs: ["roms"]`, a `runnerId` that
   differs from the file name, or a game location naming a dot-less runner id without a runner profile, fail
   registry CI. Runner ids contain no dots, which is how they are told apart from Android package names.
7. **Lock rules exist for runners where a file really signals "in use".** A `lock` rule records the file on the
   game's location. With effect `warn` (the default) a restore asks for explicit confirmation ("Restore anyway");
   with `block` it is refused. The registry must not guess a meaning. **Finding (maintainer's device):** Peanuts
   Native's `<titleID>.lock` files are 0 bytes and are present while the game is fully closed, so their presence
   does not mean "in use" (probably a persistent lock file). The Peanuts profile therefore *ignores* them. A
   first version treated them as a `warn` lock, which showed a false warning on every game. Real in-use detection
   belongs to Phase 2 session detection (`UsageStatsManager` on the runner app), not to file presence. The generic
   `lock` rule type stays in the schema, and the restore dialog stays, for runners where a file's presence is
   meaningful.
8. **The bundled registry is generated and kept honest.** `app/src/main/assets/registry.json` is output of
   `./gradlew :registry-schema:run --args="build-index <registry> <file> --version <v>"` for the tether-registry
   commit in `registry-pin.txt`. Two checks: a unit test validates every bundled profile and that the app loads
   it without warnings; and CI checks out tether-registry at the pinned commit and fails
   (`:registry-schema:verifyBundledRegistry`) if the bundled file differs from `build-index` output. Bumping the
   pin is a deliberate commit that also regenerates the file. The registry's own workflow still pins this repo at a
   tag (ADR 0003) and now validates the whole registry root (`games/` and `runners/`).

## Consequences

- Supporting a new runner is a registry pull request, not an app release.
- A runner-matched location has `rootPath ""` plus patterns, so a restore lists the whole granted folder through
  the filtered tree. That is correct but not minimal; acceptable for the size of save folders handled here.
- Room schema v1 was edited in place (Phase 1 had not shipped); development installs must uninstall the old
  debug app once.
- Some patterns people are used to (backreferences, lookahead) cannot be written. Patterns that need them must be
  rewritten with alternation or character classes.
- Zipped ROMs are noted but not hashed (unchanged; logged as a follow-up).
- RetroArch's profile is covered by synthetic tests only; it has not been verified against a real device.
