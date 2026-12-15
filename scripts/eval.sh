#!/usr/bin/env bash
# @file_purpose Runs the retrieval eval (all eval_sets/ files) with the standard config (configuration.json via idx.sh); extra args pass to the eval command
# @keywords eval retrieval Hit@20 MRR eval_sets launcher search repeat
# Usage: scripts/eval.sh [--repeat N] [--keywords false] [--eval_file <file|dir>] [--json true]
# To eval another corpus point LYNX_INDEX_CONFIG at its config and call `./run.sh run eval ...` instead.
exec "$(dirname "${BASH_SOURCE[0]}")/idx.sh" eval "$@"
