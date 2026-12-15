#!/bin/bash
# @file_purpose run.sh package-local command: builds the package, checks its structure and stores a versioned copy in ~/lynx_releases or LYNX_RELEASE_DIR (releases are kept locally, not on GitHub; ticket 3156b)
# @keywords package-local release tarball version lynx_releases LYNX_RELEASE_DIR local dispatcher
# Not meant to be called directly: ./run.sh package-local <version>   e.g. ./run.sh package-local 1.8.0
# Documented exception: keeps its own `set -euo pipefail` (as the former package_local.sh); do not copy it to other scripts.
set -euo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/lib/run_env.sh"
source "$(dirname "${BASH_SOURCE[0]}")/lib/run_package_checks.sh"
cd "$PROJECT_ROOT"

RELEASE_DIR="${LYNX_RELEASE_DIR:-$HOME/lynx_releases}"

if [ $# -ne 1 ]; then
    echo "Usage: ./run.sh package-local <version>   (e.g. ./run.sh package-local 1.8.0)" >&2
    exit 1
fi
version="$1"
[[ "$version" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || { echo "Invalid version '$version': expected x.y.z (e.g. 1.8.0)" >&2; exit 1; }

# Fail early if the requested version is not the one in the source.
src_version="$(source_version)"
if [ "$src_version" != "$version" ]; then
    echo "Version mismatch: requested $version but src/lynxindex/LynxIndexCLI.java has $src_version. Bump the version first." >&2
    exit 1
fi

"$PROJECT_ROOT/scripts/run_package.sh"

built="$(java -jar dist/lynx-index.jar version | head -n1 | tr -d '[:space:]')"
[ "$built" = "$version" ] || { echo "Built jar reports $built, expected $version" >&2; exit 1; }

check_package_structure dist/lynx-index.jar dist "$version" || exit 1

mkdir -p "$RELEASE_DIR"
target="$RELEASE_DIR/lynx-index-dist-$version.tar.gz"
[ -e "$target" ] && echo "Note: overwriting existing $target"
cp dist/lynx-index-dist.tar.gz "$target"
echo "Stored: $target ($(du -h "$target" | cut -f1))"
