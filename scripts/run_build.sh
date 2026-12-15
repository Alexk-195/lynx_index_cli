#!/bin/bash
# @file_purpose run.sh build group (build, run, clean, classpath), exec'd by the run.sh dispatcher (ticket 3153)
# @keywords run.sh build run clean classpath java TUI headless build directory dispatcher
# Not meant to be called directly: ./run.sh <build|run|clean|classpath> [args]. No set -e/-u.

source "$(dirname "${BASH_SOURCE[0]}")/lib/run_env.sh"
source "$(dirname "${BASH_SOURCE[0]}")/lib/run_compile.sh"

run_app() {
    build_project
    check_java_version
    java --enable-native-access=ALL-UNNAMED $TS_JVM_OPTS -cp "$BUILD_DIR:$RUN_CLASSPATH" lynxindex.LynxIndexCLI "$@"
}

clean_project() {
    echo -e "${YELLOW}Cleaning build artifacts...${NC}"
    rm -rf "$BUILD_DIR"/*
    echo -e "${GREEN}Clean done.${NC}"
}

case "$1" in
    build)      build_project ;;
    run)        shift; run_app "$@" ;;
    clean)      clean_project ;;
    classpath)  echo "$CLASSPATH" ;;
    *)          echo -e "${RED}run_build.sh: unknown command: $1${NC}" >&2; exit 1 ;;
esac
