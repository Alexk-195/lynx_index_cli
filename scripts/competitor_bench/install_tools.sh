#!/usr/bin/env bash
# @file_purpose Installs the pinned competitor tools of the competitor benchmark (ticket 2640) into a user-owned prefix, no sudo: ripgrep, Go + Zoekt, Typesense, tantivy-py
# @keywords competitor benchmark install ripgrep zoekt typesense tantivy go pinned version sha256 checksum no sudo prefix
# Usage: BENCH_HOME=/some/dir scripts/competitor_bench/install_tools.sh   (default BENCH_HOME=$HOME/.cache/lynx_competitor_bench)
# Everything lands in $BENCH_HOME/tools (about 1.5 GB). Release binaries are checked against the pinned sha256.
set -euo pipefail
BENCH_HOME="${BENCH_HOME:-$HOME/.cache/lynx_competitor_bench}"
T="$BENCH_HOME/tools"; D="$BENCH_HOME/dl"
mkdir -p "$T"/{rg,go,typesense,py} "$D"

fetch() {  # fetch <url> <file> <sha256>
    [ -f "$D/$2" ] || curl -sL -o "$D/$2" "$1"
    echo "$3  $D/$2" | sha256sum -c - >/dev/null || { echo "checksum mismatch for $2" >&2; exit 1; }
}

# ripgrep 15.2.0 (MIT or Unlicense)
[ -x "$T/rg/rg" ] || { fetch https://github.com/BurntSushi/ripgrep/releases/download/15.2.0/ripgrep-15.2.0-x86_64-unknown-linux-musl.tar.gz rg.tgz \
    33e15bcf1624b25cdd2a55813a47a2f95dbe126268203e76aa6a585d1e7b149c; tar xzf "$D/rg.tgz" -C "$T/rg" --strip-components=1; }

# Go 1.27.4 (BSD-3), only to build Zoekt
[ -x "$T/go/bin/go" ] || { fetch https://go.dev/dl/go1.27.4.linux-amd64.tar.gz go.tgz \
    7226736c2339719cda28fbf3a54d71aa63bcefe376e98cef00034268dab24840; tar xzf "$D/go.tgz" -C "$T/go" --strip-components=1; }

# Zoekt pseudo-version v0.0.0-20261118100613-7b032f67ffad (Apache-2.0), go install into the prefix
export GOPATH="$T/gopath" GOBIN="$T/gobin" GOCACHE="$T/gocache" GOFLAGS=-mod=mod GOTOOLCHAIN=local
for c in zoekt-index zoekt-webserver zoekt; do
    [ -x "$T/gobin/$c" ] || "$T/go/bin/go" install "github.com/sourcegraph/zoekt/cmd/$c@v0.0.0-20261118100613-7b032f67ffad"
done

# Typesense 30.2 (GPL-3.0), release binary
[ -x "$T/typesense/typesense-server" ] || { fetch https://dl.typesense.org/releases/30.2/typesense-server-30.2-linux-amd64.tar.gz ts.tgz \
    cd791605e7c6cc7be457794f534cd4b9f9d361781adb10e40020efc22840ebc3; tar xzf "$D/ts.tgz" -C "$T/typesense"; }

# tantivy-py 0.27.0 (MIT, bundles Tantivy), pip --target into the prefix (no system install)
[ -d "$T/py/tantivy" ] || pip3 install --quiet --target "$T/py" tantivy==0.27.0
echo "tools installed in $T"
