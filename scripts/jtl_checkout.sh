#!/bin/bash
# @file_purpose Reproducible JTL checkout: clones the JTL generator and checks out the commit pinned in external/jtl.pin (ticket 3300)
# @keywords JTL pin clone checkout external/jtl.pin reproducible dependency bump commit hash
# Usage: scripts/jtl_checkout.sh [target-dir]   (default: <repo>/external/jtl). Env: JTL_REPO_URL overrides the clone URL (tests).
# An existing clone is left untouched; a warning is printed when its HEAD differs from the pin. No set -e/-u.

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
PIN_FILE="${JTL_PIN_FILE:-$ROOT/external/jtl.pin}"
TARGET="${1:-$ROOT/external/jtl}"
URL="${JTL_REPO_URL:-https://github.com/Alexk-195/jtl}"

PIN="$(grep -v '^[[:space:]]*#' "$PIN_FILE" 2>/dev/null | tr -d '[:space:]')"
if ! [[ "$PIN" =~ ^[0-9a-f]{40}$ ]]; then
    echo "jtl_checkout: $PIN_FILE must contain one full 40-hex commit hash" >&2
    exit 1
fi

if [ -d "$TARGET/.git" ]; then
    HEAD_NOW="$(git -C "$TARGET" rev-parse HEAD 2>/dev/null)"
    if [ "$HEAD_NOW" = "$PIN" ]; then
        echo "JTL at pinned commit $PIN."
    else
        echo "WARNING: JTL clone $TARGET is at $HEAD_NOW, pin is $PIN (git -C $TARGET checkout $PIN)." >&2
    fi
    exit 0
fi

git clone --quiet "$URL" "$TARGET" || { echo "jtl_checkout: clone of $URL failed" >&2; exit 1; }
git -C "$TARGET" checkout --quiet "$PIN" || { echo "jtl_checkout: commit $PIN not found in $URL" >&2; exit 1; }
echo "JTL cloned and checked out at pinned commit $PIN."
