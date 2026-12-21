#!/bin/sh
# SPDX-License-Identifier: GPL-3.0-or-later
#
# Fails unless a release tag is "v" plus the version in version.txt of the commit it points to.
# Usage: scripts/check-version-tag.sh <tag> [<commit or tag object>]    (default: HEAD)

set -eu

tag="$1"
commit="${2:-HEAD}"

if ! version="$(git show "$commit^{commit}:version.txt" 2>/dev/null | tr -d '[:space:]')" || [ -z "$version" ]; then
    echo "version check: the commit of tag $tag has no version.txt" >&2
    exit 1
fi
if [ "$tag" != "v$version" ]; then
    echo "version check: tag $tag does not match version.txt ($version), expected v$version" >&2
    exit 1
fi
echo "version check: tag $tag matches version.txt" >&2
