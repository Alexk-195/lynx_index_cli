#!/bin/bash
# @file_purpose Sourced library: loads scripts/lib/third_party_files.txt into THIRD_PARTY_FILES and lists the Tree-sitter licence file names (ticket 3152)
# @keywords licences THIRD_PARTY_FILES tree-sitter licence names package check-package prepare-repo
# Sourced after run_env.sh (needs PROJECT_ROOT, EXTERNAL_DIR). Variables and functions only.

# Entries "<name>|<source below external/>" (data file: comments and empty lines skipped).
mapfile -t THIRD_PARTY_FILES < <(grep -v -e '^[[:space:]]*#' -e '^[[:space:]]*$' "$PROJECT_ROOT/scripts/lib/third_party_files.txt")

# Names of the Tree-sitter licence files: one <repo>-LICENSE per line of PINS.txt, the ICU licence and SOURCES.txt.
# Source folder external/tree-sitter/licenses/, package folder external/tree-sitter/licenses/ (dist) and META-INF/third-party/tree-sitter/ (jar).
tree_sitter_license_names() {
    grep -v '^#' "$EXTERNAL_DIR/tree-sitter/PINS.txt" | while IFS='|' read -r n _; do
        n="$(echo "$n" | xargs)"
        [ -n "$n" ] && echo "$n-LICENSE"
    done
    echo "tree-sitter-ICU-LICENSE"
    echo "SOURCES.txt"
}
