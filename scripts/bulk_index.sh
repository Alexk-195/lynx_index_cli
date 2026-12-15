#!/usr/bin/env bash
# @file_purpose One-command bulk corpus ingest: refresh --dir creates or updates the source (filter, SQLite, Meilisearch sync).
# @keywords bulk ingest refresh --dir SQLite Meilisearch filter sync source max_file_kb MEILI_MASTER_KEY
#
# Usage:
#   scripts/bulk_index.sh <source-dir> <source-name> [--max_file_kb N]
#
# Examples:
#   scripts/bulk_index.sh ~/linux_kernel_index/linux-7.0.6 linux
#   scripts/bulk_index.sh ~/linux_kernel_index/linux-7.0.6 linux --max_file_kb 256
#
# Defaults:
#   --max_file_kb: when omitted the source's stored limit is used (512 KB if none was ever given; 0 = no limit)
#
# Filter rules applied during the tree walk:
#   - VCS metadata directories (.git, .svn, .hg, .bzr, CVS, SCCS) are pruned.
#   - Binary files (null byte in the first 8 KB) are skipped.
#   - Files larger than --max_file_kb are skipped.
#
# `refresh --dir` creates the source on the first run and updates it afterwards; it writes to SQLite, syncs Meilisearch
# and compacts (no separate reindex step is needed).
#
# Meilisearch must be running at the address of the config (default localhost:7700).
# Export MEILI_MASTER_KEY (the master key of your Meilisearch) before running if auth is enabled:
#   export MEILI_MASTER_KEY=<your key>

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

if [ $# -lt 2 ]; then
    echo "Usage: $0 <source-dir> <source-name> [--max_file_kb N]"
    echo "Example: $0 ~/linux_kernel_index/linux-7.0.6 linux"
    exit 1
fi

SOURCE_DIR="$1"
SOURCE_NAME="$2"
shift 2

MAX_FILE_KB_ARGS=()
while [[ $# -gt 0 ]]; do
    case "$1" in
        --max_file_kb)
            MAX_FILE_KB_ARGS=("--max_file_kb" "$2")
            shift 2
            ;;
        *)
            echo "Unknown argument: $1" >&2
            exit 1
            ;;
    esac
done

echo "=== Bulk index: source='${SOURCE_NAME}' dir='${SOURCE_DIR}' ==="
echo ""

"${SCRIPT_DIR}/../run.sh" run refresh --dir "${SOURCE_DIR}" --source "${SOURCE_NAME}" ${MAX_FILE_KB_ARGS[@]+"${MAX_FILE_KB_ARGS[@]}"}

echo ""
echo "=== Done. Run eval to measure retrieval quality: ==="
echo "  ./run.sh run eval --source ${SOURCE_NAME}"
