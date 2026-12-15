#!/usr/bin/env bash
# @file_purpose Env setup + launcher for a named config: standard (configuration.json, lynx_index.db) or --local (configuration.local.json); no args on a terminal opens the TUI, args run one command
# @keywords idx.sh --local LYNX_INDEX_CONFIG configuration.json configuration.local.json MEILI_MASTER_KEY launcher run refresh index
# Usage: scripts/idx.sh [--local] [command and args | --headless | ...]
#   --local   use configuration.local.json instead of configuration.json
# Works from any cwd (changes to the repo root first).
# Meilisearch: export MEILI_MASTER_KEY (the key of your Meilisearch) before running; this script sets no key.
cd "$(dirname "${BASH_SOURCE[0]}")/.." || exit 1
if [ "$1" = "--local" ]; then
    shift
    export LYNX_INDEX_CONFIG=configuration.local.json
else
    export LYNX_INDEX_CONFIG=configuration.json
fi
exec ./run.sh run "$@"
