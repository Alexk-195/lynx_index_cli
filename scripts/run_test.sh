#!/bin/bash
# @file_purpose run.sh test group (test, test-summary, test-detailed, test-fast, test-one), exec'd by the run.sh dispatcher (ticket 3155)
# @keywords run.sh test junit test-fast test-one test-summary test-detailed LYNX_TEST_REPORTS_DIR Meilisearch dispatcher
# Not meant to be called directly: ./run.sh <test|test-summary|test-detailed|test-fast|test-one> [target]. No set -e/-u.

source "$(dirname "${BASH_SOURCE[0]}")/lib/run_env.sh"
source "$(dirname "${BASH_SOURCE[0]}")/lib/run_compile.sh"
source "$(dirname "${BASH_SOURCE[0]}")/lib/run_meili_test.sh"
source "$(dirname "${BASH_SOURCE[0]}")/lib/run_test_parallel.sh"

# run_junit <details> <junit selector args...>
run_junit() {
    local details="$1"
    shift
    check_java_version
    java --enable-native-access=ALL-UNNAMED $TEST_JVM_OPTS -jar "$JUNIT_JAR" execute \
        --classpath "$BUILD_DIR:$CLASSPATH" \
        "$@" \
        --details="$details"
}

# run_tests <details> <label>: all tests. "summary": one JVM per test class, LYNX_TEST_JOBS at once, then the "serial" tests alone
# (ticket 3360, lib/run_test_parallel.sh); "verbose": one JVM in tree mode, as before.
# LYNX_TEST_REPORTS_DIR=<dir> additionally writes JUnit XML reports (per-test times) there (parallel: one subfolder per class).
run_tests() {
    setup_test_index
    echo -e "${GREEN}Building and running tests ($2)...${NC}"
    compile_all
    if [ "$1" = summary ]; then
        run_tests_parallel
        return $?
    fi
    local extra=()
    [ -n "${LYNX_TEST_REPORTS_DIR:-}" ] && extra+=(--reports-dir "$LYNX_TEST_REPORTS_DIR")
    run_junit "$1" --scan-classpath "${extra[@]}"
}

# Ticket 2985 (E9): the pure unit part only: no Meilisearch is started and tests tagged "meili" or "slow" are excluded.
# The full suite (run_tests) stays the gate before commits.
run_tests_fast() {
    setup_test_index no-meili
    echo -e "${GREEN}Building and running fast tests (excluding tags meili, slow)...${NC}"
    compile_all
    local start=$SECONDS
    run_tests_parallel --exclude-tag meili --exclude-tag slow
    local rc=$?
    echo "test-fast runtime: $((SECONDS - start)) s"
    return $rc
}

run_test_one() {
    setup_test_index
    local target="$1"
    if [ -z "$target" ]; then
        echo -e "${RED}Usage: ${RUN_SH_NAME:-$0} test-one <ClassName[#methodName]>${NC}"
        exit 1
    fi
    local class_part="${target%%#*}"
    local method_part=""
    if [[ "$target" == *"#"* ]]; then
        method_part="${target#*#}"
    fi
    # Test classes have no package declaration (default package); only add the
    # lynxindex prefix when the caller didn't already qualify the name AND the
    # class name does NOT end in "Test" (i.e. it's a production class reference).
    if [[ "$class_part" != *"."* ]] && [[ "$class_part" != *Test ]]; then
        class_part="lynxindex.$class_part"
    fi

    echo -e "${GREEN}Building and running single test: ${target}...${NC}"
    compile_all
    if [ -n "$method_part" ]; then
        run_junit verbose --select-method="${class_part}#${method_part}"
    else
        run_junit verbose --select-class="${class_part}"
    fi
}

case "$1" in
    test|test-summary) run_tests summary "summary only" ;;
    test-detailed)   run_tests verbose "verbose" ;;
    test-fast)       run_tests_fast ;;
    test-one)        shift; run_test_one "$@" ;;
    *)               echo -e "${RED}run_test.sh: unknown command: $1${NC}" >&2; exit 1 ;;
esac
