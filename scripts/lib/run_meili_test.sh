#!/bin/bash
# @file_purpose Sourced library: throw-away Meilisearch for the test runs (free port 7792..7799, temp data dir, random key, cleanup traps; MEILI_TEST_URL opt-in) (ticket 3155)
# @keywords run.sh Meilisearch test index throw-away ensure_meili_running setup_test_index cleanup MEILI_TEST_URL MEILI_BIN trap port
# Sourced, never executed (after run_env.sh). Functions plus the test-run state variables; no set -e/-u.

# Pretest (ticket 2985, D1): tests never touch an instance you run yourself by default. A throw-away Meilisearch is started
# from $MEILI_BIN (or `meilisearch` on PATH) on a free dedicated port (first free of 7792..7799) with a temp data dir and a
# random master key, and only that PID is stopped at exit (the temp dir is removed, so no lynx_test_* index can be left behind).
# Opt in to an existing instance with MEILI_TEST_URL (e.g. MEILI_TEST_URL=http://localhost:7700 and MEILI_MASTER_KEY=<key>):
# then nothing is started when it answers, and the run's lynx_test_* index is deleted at exit.
MEILI_TEST_URL="${MEILI_TEST_URL:-}"
MEILI_STARTED_PID=""
MEILI_TMP_DIR=""
TEST_INDEX=""
meili_is_up() {
    curl -s -m 3 "$MEILI_TEST_URL/health" 2>/dev/null | grep -q '"status":"available"'
}
port_in_use() {
    (exec 3<>"/dev/tcp/127.0.0.1/$1") 2>/dev/null && { exec 3>&- 3<&-; return 0; }
    return 1
}
stop_started_meili() {
    if [ -n "$MEILI_STARTED_PID" ]; then
        kill "$MEILI_STARTED_PID" 2>/dev/null || true
        wait "$MEILI_STARTED_PID" 2>/dev/null || true
    fi
    [ -n "$MEILI_TMP_DIR" ] && rm -rf "$MEILI_TMP_DIR"
}
cleanup_test_run() {
    cleanup_test_index
    stop_started_meili
}
ensure_meili_running() {
    local external=false
    if [ -n "$MEILI_TEST_URL" ]; then
        external=true
        if meili_is_up; then
            echo "Meilisearch is up on $MEILI_TEST_URL (MEILI_TEST_URL; not started or stopped by run.sh)."
            if [ -z "${MEILI_MASTER_KEY:-}" ]; then
                echo -e "${YELLOW}MEILI_MASTER_KEY is not set; tests only work if this instance runs without a master key.${NC}"
            fi
            return 0
        fi
    fi
    local bin="${MEILI_BIN:-}"
    [ -z "$bin" ] && bin="$(command -v meilisearch 2>/dev/null || true)"
    if [ -z "$bin" ] || [ ! -x "$bin" ]; then
        echo -e "${RED}No Meilisearch binary: set MEILI_BIN (or put meilisearch on PATH); the tests start a throw-away" \
            "instance on a dedicated port. Or point MEILI_TEST_URL at a running instance (and set MEILI_MASTER_KEY).${NC}"
        exit 1
    fi
    if ! $external; then
        local port
        for port in $(seq 7792 7799); do
            port_in_use "$port" || break
        done
        if port_in_use "$port"; then
            echo -e "${RED}No free port in 7792..7799 for the test Meilisearch.${NC}"; exit 1
        fi
        MEILI_TEST_URL="http://127.0.0.1:$port"
        # a key of your own environment belongs to your instance, not to this throw-away one
        MEILI_MASTER_KEY=""
    fi
    # No built-in key: the CLI's client reads MEILI_MASTER_KEY, so export one (random for an instance started here).
    [ -z "${MEILI_MASTER_KEY:-}" ] && MEILI_MASTER_KEY="$(head -c 24 /dev/urandom | od -An -tx1 | tr -d ' \n')"
    export MEILI_MASTER_KEY
    local addr="${MEILI_TEST_URL#*://}"
    # ticket 3360: the throw-away data dir lives in RAM (/dev/shm) when there is one: LMDB fsyncs every task, and with
    # several test JVMs at once the disk made one task take as long as a whole test (override: MEILI_TEST_TMPDIR)
    local tmpbase="${MEILI_TEST_TMPDIR:-}"
    [ -z "$tmpbase" ] && [ -d /dev/shm ] && [ -w /dev/shm ] && tmpbase=/dev/shm
    MEILI_TMP_DIR=$(mktemp -d ${tmpbase:+-p "$tmpbase"})
    echo "Starting Meilisearch from $bin on $addr (db and log in $MEILI_TMP_DIR)..."
    # ticket 3360: with the defaults (2/3 of the RAM as indexing memory, half of the cores as threads) every indexing task of this
    # throw-away instance costs about 1.2 s even for one tiny document; 256 MiB and 2 threads make it 0.07 s.
    "$bin" --master-key "$MEILI_MASTER_KEY" --http-addr "$addr" --no-analytics \
        --max-indexing-memory 256MiB --max-indexing-threads 2 \
        --db-path "$MEILI_TMP_DIR/data.ms" --dump-dir "$MEILI_TMP_DIR/dumps" \
        --snapshot-dir "$MEILI_TMP_DIR/snapshots" > "$MEILI_TMP_DIR/meili.log" 2>&1 &
    MEILI_STARTED_PID=$!
    local i
    for i in $(seq 1 30); do
        if meili_is_up; then
            echo "Meilisearch is up on $MEILI_TEST_URL (started by run.sh, pid $MEILI_STARTED_PID)."
            return 0
        fi
        sleep 1
    done
    echo -e "${RED}Meilisearch did not become healthy within 30s; see $MEILI_TMP_DIR/meili.log${NC}"
    exit 1
}

# Ticket 1680: tests run against a throw-away Meili index, never the default lynx_index.
# setup_test_index [no-meili]: with "no-meili" (test-fast) nothing is started and Meilisearch is pointed at a dead port.
setup_test_index() {
    TEST_INDEX="lynx_test_$$_$(date +%s)"
    # Ticket 3360: JUnit's parallel mode is switched on, but every class and method stays on the main thread (same_thread) unless it
    # opts in with @Execution(CONCURRENT): classes whose tests are independent processes or generator runs overlap their waiting.
    TEST_JVM_OPTS="-Dlynx.meili_index_name=$TEST_INDEX $TS_JVM_OPTS -Djunit.jupiter.execution.parallel.enabled=true"
    TEST_JVM_OPTS="$TEST_JVM_OPTS -Djunit.jupiter.execution.parallel.mode.default=same_thread"
    TEST_JVM_OPTS="$TEST_JVM_OPTS -Djunit.jupiter.execution.parallel.mode.classes.default=same_thread"
    TEST_JVM_OPTS="$TEST_JVM_OPTS -Djunit.jupiter.execution.parallel.config.strategy=fixed"
    TEST_JVM_OPTS="$TEST_JVM_OPTS -Djunit.jupiter.execution.parallel.config.fixed.parallelism=4"
    echo "Test Meilisearch index: $TEST_INDEX"
    trap cleanup_test_run EXIT
    trap 'exit 130' INT TERM
    if [ "${1:-}" = "no-meili" ]; then
        export LYNX_REQUIRE_MEILI=0
        TEST_JVM_OPTS="-Dlynx.meili_host=http://127.0.0.1:1 -Dlynx.meili_test_url=http://127.0.0.1:1 $TEST_JVM_OPTS"
        return 0
    fi
    # Ticket 3290: strict mode, a Meilisearch test that finds no Meilisearch fails instead of skipping (override: LYNX_REQUIRE_MEILI=0)
    export LYNX_REQUIRE_MEILI="${LYNX_REQUIRE_MEILI:-1}"
    ensure_meili_running
    # Ticket 3360: poll Meilisearch tasks every 10 ms instead of 500 ms (a small task on a local instance takes a few ms)
    TEST_JVM_OPTS="-Dlynx.meili_host=$MEILI_TEST_URL -Dlynx.meili_test_url=$MEILI_TEST_URL -Dlynx.meili_poll_ms=10 $TEST_JVM_OPTS"
}
cleanup_test_index() {
    # a started throw-away instance goes away with its temp dir; only an instance of your own needs the index deleted
    [ -n "$TEST_INDEX" ] && [ -z "$MEILI_STARTED_PID" ] && [ -n "$MEILI_TEST_URL" ] || return 0
    local auth="Authorization: Bearer ${MEILI_MASTER_KEY:-}" uid
    curl -s -X DELETE -H "$auth" "$MEILI_TEST_URL/indexes/$TEST_INDEX" > /dev/null 2>&1 || true
    # ticket 3360: the parallel run gives every test class its own index <TEST_INDEX>_<Class>
    for uid in $(curl -s -H "$auth" "$MEILI_TEST_URL/indexes?limit=1000" 2>/dev/null \
            | grep -o "\"uid\":\"${TEST_INDEX}_[A-Za-z0-9_]*\"" | cut -d'"' -f4); do
        curl -s -X DELETE -H "$auth" "$MEILI_TEST_URL/indexes/$uid" > /dev/null 2>&1 || true
    done
}
