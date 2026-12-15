#!/bin/bash
# @file_purpose Sourced library: project paths, colours, javac flags, Tree-sitter and jar/classpath variables and check_java_version for run.sh (ticket 3152)
# @keywords run.sh environment PROJECT_ROOT classpath RUN_CLASSPATH colours JAVAC_FLAGS tree-sitter jar java version
# Sourced, never executed. Variables and functions only: no output, no exit at source time, no set -e/-u.
# PROJECT_ROOT comes from this file's own location (scripts/lib/../..), never from the cwd.

export LC_NUMERIC=C
export LC_MESSAGES=C

PROJECT_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
SRC_DIR="$PROJECT_ROOT/src"
BUILD_DIR="$PROJECT_ROOT/build"
EXTERNAL_DIR="$PROJECT_ROOT/external"

RED='\033[0;31m'
GREEN='\033[0;32m'
YELLOW='\033[1;33m'
NC='\033[0m'

JAVAC_FLAGS="-Xlint:deprecation --release 24"

# Tree-sitter native libraries (ticket 2382): committed under external/tree-sitter/<os>-<arch>/, passed to the
# JVM as -Dlynx.treesitter.dir. Override the directory with LYNX_TREESITTER_DIR.
TS_PLATFORM="$(uname -s | tr '[:upper:]' '[:lower:]')-$(uname -m)"
TS_LIB_DIR="${LYNX_TREESITTER_DIR:-$EXTERNAL_DIR/tree-sitter/$TS_PLATFORM}"
TS_JVM_OPTS="-Dlynx.treesitter.dir=$TS_LIB_DIR"

SQLITE_JAR="$EXTERNAL_DIR/sqlite-jdbc/sqlite-jdbc-3.51.1.0.jar"
JUNIT_JAR="$EXTERNAL_DIR/junit-platform/junit-platform-console-standalone.jar"
JACKSON_DIR="$EXTERNAL_DIR/jackson"
JACKSON_CP="$JACKSON_DIR/jackson-databind-2.19.2.jar:$JACKSON_DIR/jackson-core-2.19.2.jar:$JACKSON_DIR/jackson-annotations-2.19.2.jar"
# Ticket 1961: JLine 3 (BSD-3) terminal library for the TUI; see external/jline/VERSIONS.txt
JLINE_JAR="$EXTERNAL_DIR/jline/jline-3.30.17.jar"
# RUN_CLASSPATH: what the application needs (build, run, package). CLASSPATH adds JUnit for compiling and running tests.
RUN_CLASSPATH="$SQLITE_JAR:$JACKSON_CP:$JLINE_JAR"
CLASSPATH="$RUN_CLASSPATH:$JUNIT_JAR"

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
