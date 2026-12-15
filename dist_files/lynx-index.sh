#!/bin/bash
# @file_purpose Main launcher of the distribution package: full-screen TUI on a terminal, one-shot command with arguments, plain prompt without a TTY
# @keywords lynx-index.sh TUI launcher --headless --no-tui --auto-refresh distribution LYNX_TREESITTER_DIR lynx.treesitter.dir entry point
# Usage: ./lynx-index.sh [--config <file>] [--auto-refresh] [--no-tui | --headless] [command args...]
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
export LC_NUMERIC=C
# Fail early with a clear message when the Java on PATH is older than 24.
check_java_version() {
    local line ver major
    line=$(java -version 2>&1 | grep -m1 -E '^(openjdk|java) version')
    ver=$(printf '%s\n' "$line" | sed -n 's/.*version "\([^"]*\)".*/\1/p')
    case "$ver" in
        1.*) major=${ver#1.}; major=${major%%[!0-9]*} ;;
        *)   major=${ver%%[!0-9]*} ;;
    esac
    if [ -z "$major" ] || [ "$major" -lt 24 ]; then
        echo "lynx_index needs Java 24 or newer, found ${major:-unknown}" >&2
        exit 1
    fi
}
check_java_version
# Tree-sitter native libraries shipped next to the jar (override: LYNX_TREESITTER_DIR)
TS_PLATFORM="$(uname -s | tr '[:upper:]' '[:lower:]')-$(uname -m)"
TS_LIB_DIR="${LYNX_TREESITTER_DIR:-$SCRIPT_DIR/external/tree-sitter/$TS_PLATFORM}"
exec java --enable-native-access=ALL-UNNAMED -Dlynx.treesitter.dir="$TS_LIB_DIR" $JAVA_OPTS -jar "$SCRIPT_DIR/lynx-index.jar" "$@"
