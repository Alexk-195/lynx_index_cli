#!/usr/bin/env bash
# @file_purpose One-command runner of the competitor benchmark (ticket 2640): installs tools, prepares corpora, starts scratch services (Meilisearch, lynx MCP, Zoekt, Typesense) under timeout, runs bench.py
# @keywords competitor benchmark run one command scratch meilisearch 7740 lynx mcp zoekt typesense timeout repeatable analysis_data
# Usage: BENCH_HOME=<dir> [CORPORA=doxygen,opencv,scifact,...] [SYSTEMS=lynx,rg_rank,...] scripts/competitor_bench/run_benchmark.sh [extra bench.py args]
# Corpora checkouts: LYNX_REPOS_DIR (default ~/repos). Meilisearch binary: MEILI_BIN (default: meilisearch on the PATH).
# Defaults: BENCH_HOME=$HOME/.cache/lynx_competitor_bench, CORPORA=doxygen,opencv,scifact,squad,narrativeqa,finqa,legalquad
# Never touches the live Meilisearch (7700/7701), live DB or live MCP server: it uses ports 7740-7749, its own SQLite DB and
# its own Meilisearch data dir under $BENCH_HOME. Services are started under `timeout 7200` and expire on their own.
# Delete $BENCH_HOME/lynx and $BENCH_HOME/work/idx (and restart the services) to force a fresh index build.
set -euo pipefail
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"; ROOT="$(cd "$HERE/../.." && pwd)"
export BENCH_HOME="${BENCH_HOME:-$HOME/.cache/lynx_competitor_bench}"
export MEILI_MASTER_KEY="${MEILI_MASTER_KEY:-aSampleMasterKey123456}"
MEILI_BIN="${MEILI_BIN:-meilisearch}"
MEILI_PORT="${MEILI_PORT:-7740}"; MCP_PORT="${MCP_PORT:-7745}"; TS_PORT="${TS_PORT:-7747}"; ZOEKT_PORT="${ZOEKT_PORT:-7748}"; ZOEKT_CTAGS_PORT="${ZOEKT_CTAGS_PORT:-7742}"
CORPORA="${CORPORA:-doxygen,opencv,scifact,squad,narrativeqa,finqa,legalquad}"
SYSTEMS="${SYSTEMS:-lynx,rg_rank,rg_all,zoekt,zoekt_ctags,tantivy,sqlite_fts5,typesense}"
W="$BENCH_HOME/work"; T="$BENCH_HOME/tools"; TS_DATA="${TS_DATA:-$BENCH_HOME/ts_run/data}"
mkdir -p "$W" "$BENCH_HOME/lynx" "$BENCH_HOME/meili" "$TS_DATA" "$W/idx/zoekt" "$W/idx/zoekt_ctags" "$T/ctagsbin"

"$HERE/install_tools.sh" >/dev/null
for c in ${CORPORA//,/ }; do
    [ -f "$W/queries/$c.jsonl" ] || python3 "$HERE/prepare.py" "$W" "$c"
done

# lynx config: separate DB and Meili index, MCP HTTP on $MCP_PORT, derived from the repo defaults
CFG="$BENCH_HOME/lynx/cfg.json"
python3 - "$ROOT" "$CFG" "$BENCH_HOME" "$MEILI_PORT" "$MCP_PORT" <<'PY'
import json, os, sys
root, cfg, home, mp, hp = sys.argv[1:]
base = json.load(open(os.path.join(root, "configuration.json"))) if os.path.exists(os.path.join(root, "configuration.json")) else {}
base.update({"database_name": home + "/lynx/lynx.db", "meili_host": "http://localhost:" + mp, "meili_index_name": "bench2640",
             "mcp_http_enabled": "True", "mcp_http_bind_address": "127.0.0.1", "mcp_http_port": hp, "mcp_http_auth_token": "None",
             "auto_refresh_enabled": "False", "history_file": home + "/lynx/hist", "log_file": home + "/lynx/lynx.log"})
json.dump(base, open(cfg, "w"), indent=1)
PY

up() { curl -s -m 3 "$1" >/dev/null 2>&1; }
if ! up "http://127.0.0.1:$MEILI_PORT/health"; then
    (cd "$BENCH_HOME/meili" && nohup timeout 7200 "$MEILI_BIN" --master-key "$MEILI_MASTER_KEY" --db-path ./data.ms \
        --http-addr 127.0.0.1:$MEILI_PORT --log-level WARN > meili.log 2>&1 &)
    sleep 4
fi
if ! up "http://127.0.0.1:$ZOEKT_PORT/"; then
    nohup timeout 7200 "$T/gobin/zoekt-webserver" -index "$W/idx/zoekt" -listen 127.0.0.1:$ZOEKT_PORT -rpc > "$BENCH_HOME/zoekt.log" 2>&1 &
fi
# Zoekt only uses symbol information when a binary named `universal-ctags` is on PATH; the machine has Universal Ctags as `ctags`
[ -e "$T/ctagsbin/universal-ctags" ] || ln -s "$(command -v ctags)" "$T/ctagsbin/universal-ctags"
if ! up "http://127.0.0.1:$ZOEKT_CTAGS_PORT/"; then
    nohup timeout 7200 "$T/gobin/zoekt-webserver" -index "$W/idx/zoekt_ctags" -listen 127.0.0.1:$ZOEKT_CTAGS_PORT -rpc > "$BENCH_HOME/zoekt_ctags.log" 2>&1 &
fi
if ! up "http://127.0.0.1:$TS_PORT/health"; then
    nohup timeout 7200 "$T/typesense/typesense-server" --data-dir "$TS_DATA" --api-key tskey \
        --api-address 127.0.0.1 --api-port $TS_PORT \
        --peering-address 127.0.0.1 --peering-port $((TS_PORT + 1000)) > "$BENCH_HOME/ts_run/ts.log" 2>&1 &
fi
if ! up "http://127.0.0.1:$MCP_PORT/"; then
    (cd "$ROOT" && nohup timeout 7200 ./run.sh run --config "$CFG" --headless > "$BENCH_HOME/lynx/server.out" 2>&1 &)
    for i in $(seq 1 60); do grep -q "Listening on" "$BENCH_HOME/lynx/server.out" 2>/dev/null && break; sleep 1; done
fi
sleep 3

python3 "$HERE/bench.py" --work "$W" --corpora "$CORPORA" --systems "$SYSTEMS" --lynx_cfg "$CFG" \
    --lynx_url "http://127.0.0.1:$MCP_PORT/mcp" --meili_url "http://127.0.0.1:$MEILI_PORT" \
    --zoekt_url "http://127.0.0.1:$ZOEKT_PORT" --zoekt_ctags_url "http://127.0.0.1:$ZOEKT_CTAGS_PORT" --ctags_dir "$T/ctagsbin" --typesense_url "http://127.0.0.1:$TS_PORT" \
    --rg "$T/rg/rg" --zoekt_bin "$T/gobin" --tantivy_py "$T/py" --typesense_data "$TS_DATA" "$@"
