#!/bin/bash
# @file_purpose Sourced library: parallel test run, one JVM per test class with its own Meilisearch index, a serial tail for timing tests, summed result (ticket 3360)
# @keywords run.sh test parallel LYNX_TEST_JOBS one JVM per class serial tag junit summary Meilisearch index per class timing tests
# Sourced, never executed (after run_env.sh, run_compile.sh, run_meili_test.sh). Needs run_junit from run_test.sh. No set -e/-u.
#
# Why processes and not JUnit's own parallel mode: the data layer (Database), the console, MeiliClient.POLL_INTERVAL_MS and many
# System properties are process-wide singletons that the tests set and reset, so classes cannot share a JVM. One JVM per class
# is isolated by construction, and every class gets its own Meilisearch index (lynx_test_<pid>_<ts>_<Class>), so source names
# of different classes never meet. Tests tagged "serial" (timing thresholds that a loaded machine would disturb) run afterwards
# in one JVM with nothing else running.

# Flags of the per-class JVMs: many short JVMs at once are CPU-bound, and the C1 compiler alone with the serial collector costs far
# less CPU than the default tiered C2 + G1 (test-fast 64 s -> 39 s). LYNX_TEST_JVM_FLAGS overrides them.
TEST_PAR_JVM_FLAGS="${LYNX_TEST_JVM_FLAGS:--XX:+UseSerialGC -XX:TieredStopAtLevel=1}"

# Number of JVMs at once: LYNX_TEST_JOBS, default half of the cores (at least 2). LYNX_TEST_JOBS=1 runs the classes one after another.
test_jobs() {
    local n="${LYNX_TEST_JOBS:-}"
    if [ -z "$n" ]; then
        n=$(( $(nproc 2>/dev/null || echo 4) / 2 ))
        [ "$n" -lt 2 ] && n=2
    fi
    echo "$n"
}

# Class names of all test classes (default package, file name ends in Test.java), biggest source file first so that the long
# classes start early and the short ones fill the gaps at the end.
test_class_list() {
    ls -S "$SRC_DIR"/test/*Test.java 2>/dev/null | sed -e 's|.*/||' -e 's|\.java$||'
}

# run_one_class <class> <outdir> <junit args...>: one JVM, output in <outdir>/<class>.out, exit status in <outdir>/<class>.rc
run_one_class() {
    local cls="$1" outdir="$2"
    shift 2
    local start=$SECONDS extra=()
    [ -n "${LYNX_TEST_REPORTS_DIR:-}" ] && extra+=(--reports-dir "$LYNX_TEST_REPORTS_DIR/$cls")
    java --enable-native-access=ALL-UNNAMED $TEST_JVM_OPTS $TEST_PAR_JVM_FLAGS "-Dlynx.meili_index_name=${TEST_INDEX}_$cls" \
        -jar "$JUNIT_JAR" execute --classpath "$BUILD_DIR:$CLASSPATH" --select-class="$cls" "${extra[@]}" \
        "$@" --details=summary > "$outdir/$cls.out" 2>&1
    echo $? > "$outdir/$cls.rc"
    echo "$((SECONDS - start)) $cls" > "$outdir/$cls.time"
}

# sum_counter <label> <files...>: sum of the "[ N tests <label> ]" lines of JUnit's summary
sum_counter() {
    local label="$1"
    shift
    cat "$@" 2>/dev/null | sed -n "s/^\[ *\([0-9]*\) tests $label *\].*/\1/p" | awk '{s += $1} END {print s + 0}'
}

# run_tests_parallel <junit selector args...>: the parallel phase (classes, "serial" excluded) and the serial phase ("serial" only)
run_tests_parallel() {
    check_java_version
    local jobs outdir start=$SECONDS cls
    jobs=$(test_jobs)
    outdir=$(mktemp -d)
    echo "Running test classes with $jobs JVMs at once (LYNX_TEST_JOBS), then the serial tests alone..."
    # own pid list: a plain `wait` or `jobs` would also see the Meilisearch this shell started in the background
    local pids=() p alive
    for cls in $(test_class_list); do
        while :; do
            alive=()
            for p in "${pids[@]}"; do kill -0 "$p" 2>/dev/null && alive+=("$p"); done
            pids=("${alive[@]}")
            [ "${#pids[@]}" -lt "$jobs" ] && break
            sleep 0.2
        done
        run_one_class "$cls" "$outdir" "$@" --exclude-tag serial &
        pids+=($!)
    done
    for p in "${pids[@]}"; do wait "$p"; done
    local par=$((SECONDS - start))
    # serial tail: everything tagged "serial", alone in one JVM
    local extra=()
    [ -n "${LYNX_TEST_REPORTS_DIR:-}" ] && extra+=(--reports-dir "$LYNX_TEST_REPORTS_DIR/serial")
    java --enable-native-access=ALL-UNNAMED $TEST_JVM_OPTS "-Dlynx.meili_index_name=${TEST_INDEX}_serial" \
        -jar "$JUNIT_JAR" execute --classpath "$BUILD_DIR:$CLASSPATH" --scan-classpath "${extra[@]}" \
        "$@" --include-tag serial --details=summary > "$outdir/zz_serial.out" 2>&1
    echo $? > "$outdir/zz_serial.rc"

    local rc=0 f bad=0
    for f in "$outdir"/*.rc; do
        if [ "$(cat "$f")" != 0 ]; then rc=1; bad=$((bad + 1)); fi
    done
    local found ok failed aborted skipped
    found=$(sum_counter found "$outdir"/*.out); ok=$(sum_counter successful "$outdir"/*.out)
    failed=$(sum_counter failed "$outdir"/*.out); aborted=$(sum_counter aborted "$outdir"/*.out)
    skipped=$(sum_counter skipped "$outdir"/*.out)
    # a failing class: its own summary with the failure details (the passing ones stay quiet)
    for f in "$outdir"/*.rc; do
        [ "$(cat "$f")" = 0 ] || { echo "=== $(basename "$f" .rc): exit status $(cat "$f") ==="; cat "${f%.rc}.out"; }
    done
    echo "Slowest classes (seconds, one JVM each):"
    cat "$outdir"/*.time 2>/dev/null | sort -rn | head -5 | sed 's/^/    /'
    echo "parallel phase: $par s, serial phase: $((SECONDS - start - par)) s"
    echo
    echo "Test run finished after $(( (SECONDS - start) * 1000 )) ms"
    printf '[ %9s tests found           ]\n[ %9s tests skipped         ]\n[ %9s tests successful      ]\n' "$found" "$skipped" "$ok"
    printf '[ %9s tests aborted         ]\n[ %9s tests failed          ]\n' "$aborted" "$failed"
    [ "$found" -gt 0 ] || rc=1
    [ "$failed" = 0 ] || rc=1
    rm -rf "$outdir"
    return $rc
}
