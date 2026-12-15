#!/bin/bash
# @file_purpose Compiles and runs the ticket 3020 grep trigram index prototype (build / bench) against a lynx build dir and a copied database; never the live DB.
# @keywords run_bench GrepIndexProto compile classpath build bench cold warm evict trigram index prototype ticket 3020
# Usage:
#   LYNX_BUILD=<repo copy>/build scripts/grep_index/run_bench.sh build --db <copy.db> --out <dir> [--bitmap 4096] [--sqlite true]
#   LYNX_BUILD=<repo copy>/build scripts/grep_index/run_bench.sh bench --db <copy.db> --out <dir> --patterns <tsv> [--reps 5]
#       [--cold true --evict "python3 scripts/grep_index/evict.py <listfile>"] [--store file|sqlite] [--tsv out.tsv]
# LYNX_BUILD defaults to ./build of this repo; point it at a build of a copied tree when a live server runs from ./build.
# Output classes go to ${PROTO_OUT:-/tmp/grep_index_proto}. JVM heap: ${PROTO_XMX:-12g}.
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
BUILD="${LYNX_BUILD:-$ROOT/build}"
OUT="${PROTO_OUT:-/tmp/grep_index_proto}"
CP="$BUILD:$ROOT/external/sqlite-jdbc/sqlite-jdbc-3.51.1.0.jar:$(ls "$ROOT"/external/jackson/jackson-*.jar | tr '\n' ':')"
mkdir -p "$OUT"
SRC="$ROOT/scripts/grep_index/GrepIndexProto.java"
if [ ! -f "$OUT/lynxindex/GrepIndexProto.class" ] || [ "$SRC" -nt "$OUT/lynxindex/GrepIndexProto.class" ]; then
    javac -cp "$CP" -d "$OUT" "$SRC"
fi
exec java -Xmx"${PROTO_XMX:-12g}" --enable-native-access=ALL-UNNAMED -cp "$OUT:$CP" lynxindex.GrepIndexProto "$@"
