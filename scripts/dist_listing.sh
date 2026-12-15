#!/usr/bin/env bash
# @file_purpose Helper (not part of any test): records tar -tzf / unzip -Z1 listings of dist/ for before/after comparison of run.sh changes (ticket 3150)
# @keywords run.sh package dist listing tar unzip golden compare ticket 3150
# Usage: scripts/dist_listing.sh <out_dir>   (run after './run.sh package' in a WORKTREE, never in the main checkout)
# Writes <out_dir>/dist_tar.txt (tarball listing) and <out_dir>/dist_jar.txt (jar listing, both sorted); compare two dirs with 'diff -r'.
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
out="${1:?usage: $0 <out_dir>}"
mkdir -p "$out" || exit 1
tar -tzf "$ROOT/dist/lynx-index-dist.tar.gz" | LC_ALL=C sort > "$out/dist_tar.txt" || exit 1
unzip -Z1 "$ROOT/dist/lynx-index.jar" | LC_ALL=C sort > "$out/dist_jar.txt" || exit 1
echo "Listings written to $out ($(wc -l < "$out/dist_tar.txt") tar entries, $(wc -l < "$out/dist_jar.txt") jar entries)"
