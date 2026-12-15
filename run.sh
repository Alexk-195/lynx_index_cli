#!/bin/bash
# @file_purpose Entry point of all build, test, run, package and generate commands: help text and dispatch (exec) to scripts/run_*.sh
# @keywords build test compile javac junit clean package entry point dispatcher Meilisearch run.sh scripts

# Pin numeric locale to C so the decimal separator is always '.' (SSH can forward a
# comma-decimal locale such as de_DE from the client): number output of the tools,
# tests and scripts stays deterministic regardless of the ambient/session locale.
export LC_NUMERIC=C

# Temporary: force English (POSIX) diagnostics so javac/java errors are in
# English regardless of the ambient locale (e.g. de_DE forwarded over SSH).
export LC_MESSAGES=C

# Thin dispatcher (ticket 3150): only PROJECT_ROOT and the colours of the lib; every command lives in scripts/run_*.sh.
source "$(dirname "${BASH_SOURCE[0]}")/scripts/lib/run_env.sh"

show_help() {
    cat << EOF
Usage: $0 <command> [options]

Commands:
    help              Show this help message
    build             Compile Java source files
    test              Build and run all unit tests, one JVM per test class in parallel (summary only; same as test-summary)
    test-detailed     Build and run all unit tests (verbose)
    test-fast         Build and run only the fast unit tests (no Meilisearch; excludes JUnit tags "meili" and "slow"). Not a gate.
    test-summary      Build and run all unit tests (summary only)
    test-one <target> Build and run a single test class or method.
                      <target> is ClassName or ClassName#methodName. Names ending in
                      "Test" are test classes (default package); any other name without
                      a dot is a production class and gets the prefix lynxindex.
    prepare-repo      Verify all external deps are present and clone JTL if needed
    run               Run the app: TUI on a terminal with no command, otherwise runs the command once.
                      Flags: --config <file> --auto-refresh --headless (HTTP MCP only) --no-tui (plain prompt)
    package           Build and create a distributable package in dist/ (jar, files) + dist/lynx-index-dist.tar.gz; then runs check-package
                      and the structure check (jar manifest, no test classes, lynx-index.sh as the only .sh)
    package-local <version>  Run package, check the structure of the package, store dist/lynx-index-dist.tar.gz as lynx-index-dist-<version>.tar.gz
                      in LYNX_RELEASE_DIR (default ~/lynx_releases). <version> must be x.y.z and equal LynxIndexCLI.VERSION.
    check-package [tarball [jar]]  Check a package (default: dist/ tarball and jar) for the licence files (ticket 2900; also run by package)
    clean             Remove build artifacts
    javadoc           Generate Javadoc HTML into build/javadoc/
    classpath         Print the compile/run classpath (used by scripts/outline.py)
    generate          Regenerate Commands files and LynxIndexConfiguration.java from configs/config.def and commands/groups/*.def
                      (also docs/mcp_tools_overview.md and .tex, the overviews of the MCP tools)
    mcp-overview-pdf  Compile docs/mcp_tools_overview.tex to build/mcp_tools_overview.pdf (needs xelatex; not part of package)

Environment:
    MEILI_MASTER_KEY  Meilisearch master key for run, and for tests only together with MEILI_TEST_URL. A throw-away Meilisearch
                      started by the tests always gets a random key.
    MEILI_BIN         Meilisearch binary the tests start (default: meilisearch on PATH)
    MEILI_TEST_URL    Opt in to an existing Meilisearch for the tests, e.g. http://localhost:7700 (needs MEILI_MASTER_KEY).
                      Default: a throw-away instance with a temp data dir on a free port of 7792..7799, never port 7700.
    LYNX_RELEASE_DIR  Directory where package-local stores the versioned tarball (default: ~/lynx_releases)
    LYNX_TEST_REPORTS_DIR  Write JUnit XML reports (per-test times) of test/test-summary/test-detailed there (one folder per test class)
    LYNX_TEST_JOBS    Test classes run at once by test/test-summary/test-fast, one JVM each (default: half of the cores; 1 = one after another)
    LYNX_TEST_JVM_FLAGS  JVM flags of those per-class JVMs (default: -XX:+UseSerialGC -XX:TieredStopAtLevel=1)
    MEILI_TEST_TMPDIR  Directory for the data of the throw-away Meilisearch (default: /dev/shm when it exists, else the system temp dir)

Examples:
    $0 build
    $0 test
    $0 test-one SearchCommandTest
    $0 test-one SearchCommandTest#someMethod
    $0 run source_add ./docs --source docs
    $0 run --config /path/to/project-a.json        # opens the TUI on a terminal
    $0 run --headless --auto-refresh               # HTTP MCP server only
    $0 run search "my query"
    $0 generate
EOF
}

case "$1" in
    build|run|clean|classpath) exec "$PROJECT_ROOT/scripts/run_build.sh" "$@" ;;
    test|test-summary|test-detailed|test-fast|test-one) RUN_SH_NAME="$0" exec "$PROJECT_ROOT/scripts/run_test.sh" "$@" ;;
    prepare-repo)    exec "$PROJECT_ROOT/scripts/run_prepare_repo.sh" "$@" ;;
    javadoc)         exec "$PROJECT_ROOT/scripts/run_javadoc.sh" "$@" ;;
    package)         exec "$PROJECT_ROOT/scripts/run_package.sh" "$@" ;;
    package-local)   shift; exec "$PROJECT_ROOT/scripts/run_package_local.sh" "$@" ;;
    check-package)   shift; exec "$PROJECT_ROOT/scripts/run_check_package.sh" "$@" ;;
    generate)        exec "$PROJECT_ROOT/scripts/run_generate.sh" "$@" ;;
    mcp-overview-pdf) "$PROJECT_ROOT/scripts/mcp_overview_pdf.sh" ;;
    help|--help|"")  show_help ;;
    *)               echo -e "${RED}Unknown command: $1${NC}"; show_help; exit 1 ;;
esac
