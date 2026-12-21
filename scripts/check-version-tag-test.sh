#!/bin/sh
# SPDX-License-Identifier: GPL-3.0-or-later
#
# Tests check-version-tag.sh and the tag part of the pre-push hook in a throw-away repository. Nothing is pushed and
# Gradle is replaced by a stub.

set -eu

root="$(cd "$(dirname "$0")/.." && pwd)"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT

export GIT_CONFIG_GLOBAL=/dev/null GIT_CONFIG_SYSTEM=/dev/null
export GIT_AUTHOR_NAME=example GIT_AUTHOR_EMAIL=example@example.invalid
export GIT_COMMITTER_NAME=example GIT_COMMITTER_EMAIL=example@example.invalid
unset GIT_DIR GIT_WORK_TREE GIT_INDEX_FILE 2>/dev/null || true

git init -q "$work"
cd "$work"
mkdir scripts
cp "$root/scripts/check-version-tag.sh" scripts/
cp "$root/.githooks/pre-push" pre-push
printf '#!/bin/sh\necho ran >> gradle-ran\n' > gradlew
chmod +x gradlew
git add scripts
git commit -q -m "no version yet"
none="$(git rev-parse HEAD)"
echo 1.2.3 > version.txt
git add version.txt
git commit -q -m "version"
good="$(git rev-parse HEAD)"
git tag -a -m "annotated" v1.2.3
annotated="$(git rev-parse v1.2.3)"
echo 9.9.9 > version.txt # not committed: only the tagged commit counts
zero=0000000000000000000000000000000000000000

failed=0
expect() { # <ok|fail> <what> <command...>
    want="$1"
    what="$2"
    shift 2
    if "$@" >/dev/null 2>&1; then got=ok; else got=fail; fi
    if [ "$got" = "$want" ]; then echo "ok: $what"; else echo "FAILED: $what (got $got)"; failed=1; fi
}
push() { # <local sha> <remote ref>
    printf '%s %s %s %s\n' "refs/x" "$1" "$2" "$zero" | sh ./pre-push
}

expect ok "the matching tag" sh scripts/check-version-tag.sh v1.2.3
expect ok "the matching annotated tag" sh scripts/check-version-tag.sh v1.2.3 "$annotated"
expect fail "another version" sh scripts/check-version-tag.sh v1.2.4 "$good"
expect fail "the uncommitted version" sh scripts/check-version-tag.sh v9.9.9 "$good"
expect fail "a commit without version.txt" sh scripts/check-version-tag.sh v1.2.3 "$none"
expect ok "pushing a branch" push "$good" refs/heads/main
expect ok "pushing the matching tag" push "$annotated" refs/tags/v1.2.3
expect ok "pushing a tag that is not a version" push "$good" refs/tags/example
expect ok "deleting a version tag" push "$zero" refs/tags/v0.0.1
rm -f gradle-ran
expect fail "pushing a tag that does not match" push "$good" refs/tags/v1.2.4
expect fail "the build not running for that tag" test -e gradle-ran
exit "$failed"
