#!/bin/bash
# @file_purpose Release tag helper: creates the local annotated tag v<version> on the release commit and prints the push command (never pushes) (ticket 3300)
# @keywords tag release annotated git version push command LynxIndexCLI.VERSION helper
# Usage: scripts/tag_release.sh <x.y.z> [commit]   (default commit: HEAD). Env: LYNX_TAG_ROOT overrides the repo root (tests). No set -e/-u.

ROOT="${LYNX_TAG_ROOT:-$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)}"
VERSION="$1"
COMMIT="${2:-HEAD}"

if ! [[ "$VERSION" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]]; then
    echo "Usage: scripts/tag_release.sh <x.y.z> [commit]" >&2; exit 1
fi
CODE_VERSION="$(git -C "$ROOT" show "$COMMIT:src/lynxindex/LynxIndexCLI.java" 2>/dev/null \
    | sed -n 's/.*String VERSION = "\([^"]*\)".*/\1/p' | head -1)"
if [ "$CODE_VERSION" != "$VERSION" ]; then
    echo "Version $VERSION != LynxIndexCLI.VERSION '$CODE_VERSION' at $COMMIT: tag the commit that carries that version." >&2; exit 1
fi
if git -C "$ROOT" rev-parse -q --verify "refs/tags/v$VERSION" >/dev/null; then
    echo "Tag v$VERSION already exists." >&2; exit 1
fi
git -C "$ROOT" tag -a "v$VERSION" -m "Release $VERSION" "$COMMIT" || exit 1
echo "Created local annotated tag v$VERSION on $(git -C "$ROOT" rev-parse --short "$COMMIT")."
echo "Not pushed. To publish: git push origin v$VERSION"
