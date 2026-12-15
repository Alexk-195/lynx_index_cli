# Developer manual, chapter 03: build, test, release

**What you learn here:** how `./run.sh` is organised and how to build and test safely (also next to a running server), which rules apply to new
dependencies, how the jar and the package are built and checked, how versions are numbered, and when the ranking regression check is due.
Adding commands and generating docs is chapter 02; the data layer and logging are chapter 04.

## Build system and the structure of run.sh

`./run.sh` wraps all build operations. Do not invoke `javac` or `java` directly: use `run.sh` targets (`./run.sh help` lists them).

`run.sh` is only a dispatcher (help text, `case`, `exec`; it must stay under 10 KB, ticket 3150). The code lives in:

| Path | Content |
|---|---|
| `scripts/run_build.sh` | `build`, `run`, `clean`, `classpath` |
| `scripts/run_test.sh` | `test`, `test-summary`, `test-detailed`, `test-fast`, `test-one` |
| `scripts/run_generate.sh` | `generate` (merges the command groups, runs the JTL generator) |
| `scripts/run_package.sh`, `scripts/run_check_package.sh` | `package`, `check-package` |
| `scripts/run_package_local.sh` | `package-local <version>` |
| `scripts/run_prepare_repo.sh`, `scripts/run_javadoc.sh` | `prepare-repo`, `javadoc` |
| `scripts/lib/run_env.sh` | sourced: project root, colours, classpath, Java version check |
| `scripts/lib/run_compile.sh` | sourced: compile, copy resources (`src/resources/<folder>/` into `build/`) |
| `scripts/lib/run_licences.sh`, `scripts/lib/third_party_files.txt` | sourced: list of shipped third-party licence files (data file) |
| `scripts/lib/run_meili_test.sh` | sourced: throw-away Meilisearch for tests, cleanup traps |
| `scripts/lib/run_package_checks.sh` | sourced: the package structure check |

Rules for a new run.sh command: it gets its own `scripts/run_<command>.sh` (header `@file_purpose`/`@keywords`, no `set -e`/`-u`; the only
exception is `run_package_local.sh`), shared code goes into a `scripts/lib/run_*.sh`, no script grows beyond about 9.5 KB, and `run.sh` only gets
its help line, a `case` branch and an `exec`. Every script finds the project root from its own location, so it works from any directory.
After a change run `python3 -m unittest scripts/test_run_sh.py` (offline, below one second): golden files in `scripts/fixtures/run_sh/`
(`help.txt`, `classpath.txt`, `unknown_command.txt`; refresh with `RUN_SH_UPDATE_GOLDEN=1`), the checks of `check-package` and `package-local`,
the script hygiene (headers, no `set -e`/`-u`) and the size limits. It is not part of `./run.sh test`.

External JARs live in `external/`. Add new dependencies there and update the classpath in `scripts/lib/run_env.sh` accordingly.
Each vendored jar keeps its exact version in the file name; record source URL, checksum and licence next
to it (see `external/jline/VERSIONS.txt` + `LICENSE.txt`) and add it to the `prepare-repo` check and the
`package` fat-jar merge in `scripts/run_package.sh`. Current runtime deps: sqlite-jdbc 3.51.1.0, Jackson 2.19.2,
JLine 3.30.17 (BSD-3, TUI terminal library), the Tree-sitter native libraries (`external/tree-sitter/`, see
`docs/tree_sitter_libraries.md`); test only: JUnit platform console standalone 1.10.0.

## Working in a worktree next to a live server

The running MCP server uses the classes in `build/` of the main directory. Therefore do not run `clean`, `build`, `test` or `generate` there while
a server is live. Work in a git worktree (`git worktree add ../<name> origin/main -b <branch>`), where `build/` is the worktree's own, and link the
untracked `external/jtl` from the main directory into it (`ln -s <main dir>/external/jtl external/jtl`). Remove the worktree when the work is
merged (`git worktree remove`). Never run two test runs at once (one run already uses `LYNX_TEST_JOBS` JVMs).

## Testing

For agents: always pipe test results of a full run into a file. Run the full test suite with: `./run.sh test-summary > ./test_results.txt`

Run a single test class with: `./run.sh test-one <TestClassName>` (or `<TestClassName>#<method>`).

How the suite runs (ticket 3360, full run from about 33 minutes to under 3): `test`, `test-summary` and `test-fast` start **one JVM per test class**
(`scripts/lib/run_test_parallel.sh`), `LYNX_TEST_JOBS` of them at once (default: half of the cores, at least 2; `LYNX_TEST_JOBS=1` runs the classes
one after another), biggest source file first. Every class gets its **own Meilisearch index** (`lynx_test_<pid>_<time>_<Class>`, the
`meili_index_name` of its JVM) in the one throw-away instance, so the source names of different classes never meet. When all classes are done, the tests
tagged `@Tag("serial")` run alone in one JVM, with nothing else on the machine. The summary at the end adds up the JUnit counters of all JVMs
(a failing class prints its failure details; the exit status is non-zero on any failure). `test-detailed` and `test-one` still use one JVM.
`LYNX_TEST_JVM_FLAGS` replaces the flags of the per-class JVMs (default `-XX:+UseSerialGC -XX:TieredStopAtLevel=1`: many short JVMs at once are limited
by CPU, and C1 alone costs far less of it than the default compiler pair).

Two settings of the throw-away Meilisearch matter for speed. With its defaults (two thirds of the RAM as indexing memory, half of the cores as indexing
threads) every indexing task cost about 1.2 s even for one tiny document; `run.sh` starts it with `--max-indexing-memory 256MiB --max-indexing-threads 2`
(0.07 s) and puts its data directory in `/dev/shm` when there is one (override: `MEILI_TEST_TMPDIR`). The test JVMs poll Meilisearch tasks every 10 ms
(`-Dlynx.meili_poll_ms=10`, default of `MeiliClient.POLL_INTERVAL_MS` is 500): a test that changes `MeiliClient.POLL_INTERVAL_MS` restores
`MeiliClient.DEFAULT_POLL_INTERVAL_MS`, never a literal 500.

Rules for writing tests (the suite must stay fast and free of flakiness):
- **Shared fixture:** a test class that only reads Meilisearch data builds it once in `@BeforeAll` (the index of its JVM is already its own); a class
  that writes uses a unique source name per test and deletes only its own documents (`source = "<name>"`) in `@AfterEach`. Never create and delete a whole
  index per test when a source-scoped cleanup does the job, and never clear an index that holds data of anyone else.
- **No state shared between classes:** classes do not share a JVM, so singletons (`Database`, system properties, `MeiliClient.POLL_INTERVAL_MS`) are safe
  inside a class and must be reset in `@AfterEach`/`@AfterAll`. Do not rely on another class having run before or after yours, and never use a fixed port or a
  fixed path outside `@TempDir`.
- **Timing tests run alone:** a test with a time threshold that a loaded machine can break (a latency limit, a "starts within 250 ms") carries
  `@Tag("serial")`: it is left out of the parallel phase and runs in the serial phase. Keep its threshold; do not loosen it. The current ones are
  `RefreshScopedTest.scopedRefresh_foregroundCommand_startsWithin250ms`, `AutoRefreshCronCommandsTest.statusSection_showsScheduleAndNextRunBasedDueIn_forCronRow`,
  `HttpMcpSchedulerTest.maxPending_shedsViaSchedulerWith503_andPingIsNotShed` and `HttpMcpSchedulerTest.fullReadLaneQueue_answersTheSame503`.
- **JUnit's own parallel mode** is switched on by `run.sh` (system properties `junit.jupiter.execution.parallel.*`, four threads), but the default of every
  class and method stays `same_thread`. A class whose tests are independent (each owns its temp dir and its processes, no singleton) may opt in with
  `@Execution(ExecutionMode.CONCURRENT)`: `DocRegistryGeneratorTest` and `ParseWorkerPoolTest` do, to overlap their waits. Inside such a class a test that
  needs a singleton gets `@ResourceLock("<name>")` or `@Isolated`. The properties are given as `-D` options and not as a `junit-platform.properties` file
  because `run.sh` copies only the folders of `src/resources/` into `build/`.
- **Wait for conditions, do not sleep:** `TestWait.waitUntil(what, condition)` (poll 1 ms, 20 s limit; a poll interval and a limit can be passed). A fixed
  `Thread.sleep` is right only for a negative check ("nothing happens in the next 150 ms") or when a test simulates work.
- **Long loops over a real tree** (every file of a repository) run through `RealTreeParallel.forEachFile`: one set of parsers per worker thread, the same
  assertions per file, counters in atomics, failures in a synchronized list.

Quick feedback while developing: `./run.sh test-fast` runs only the pure unit part (no Meilisearch is started; JUnit tags
`@Tag("meili")` and `@Tag("slow")` are excluded). It is not a gate: the full suite stays the gate before commits.
Tag a test class `@Tag("meili")` when it needs Meilisearch and `@Tag("slow")` when it takes more than a few seconds
(find them with `LYNX_TEST_REPORTS_DIR`); `@Tag("external")` is for a test that needs the outside world (a real API, the network): none exists today.
In a Meilisearch test use `TestMeili.assumeAvailable(cond, message)` instead of `assumeTrue(...)`.

Strict mode: `./run.sh test`, `test-summary`, `test-detailed` and `test-one` export `LYNX_REQUIRE_MEILI=1`. With it
`TestMeili.assumeAvailable` fails the test when Meilisearch is missing, so a missing Meilisearch can no longer give a silent green
(run.sh itself already stops when it can neither start a throw-away instance nor reach `MEILI_TEST_URL`). `test-fast` sets
`LYNX_REQUIRE_MEILI=0`; set `LYNX_REQUIRE_MEILI=0` yourself to get the old skipping behaviour in the other modes.
Set `LYNX_TEST_REPORTS_DIR=<dir>` to get JUnit XML reports with per-test times (one subfolder per test class); they also name the aborted tests.

Tests never use a Meilisearch you run yourself by default (ticket 2985). `run.sh` starts a throw-away instance from
`MEILI_BIN` (or `meilisearch` on `PATH`) on the first free port of 7792..7799 with a temp data dir and a random key, passes
its URL to the test JVM (`-Dlynx.meili_host` for the CLI config, `-Dlynx.meili_test_url` for `TestMeili.url()`), and stops
only that process at exit (also on Ctrl-C and SIGTERM); nothing is left behind. To use an existing instance (for example 7700) set
`MEILI_TEST_URL=http://localhost:7700` and `MEILI_MASTER_KEY`; the run's `lynx_test_*` index is then deleted at exit.
The test code, the throw-away instances and the benchmark scripts use the sample master key `aSampleMasterKey123456` (a documented, public development
value for a loopback-only Meilisearch, never for a reachable instance; how to set a real key: user manual [chapter 01](../manual/01-install-and-start.md#the-meilisearch-master-key-and-the-sample-key)).
In tests use `TestMeili.url()`, never a hardcoded `http://localhost:7700`. Wait with `TestWait.waitUntil`, not fixed sleeps.
The six `*ElementExtractorTest` classes (Go, Kotlin, Python, Rust, TypeScript, JavaScript) each have one "real tree" test that parses every source file of a
large checkout. It needs your own sources: set `LYNX_REAL_TREE_DIR=<directory with checkouts of real projects>` (at least 100 files of the language, read only).
Without the variable the test is skipped and the JUnit report shows the reason ("skipped: set LYNX_REAL_TREE_DIR ..."); with it the test runs like any other.
The competitor benchmark scripts read their checkouts from `LYNX_REPOS_DIR` (default `~/repos`: `opencv`, `doxygen`, `linux-7.0.6`, `cgal-v6.2.1`) and the
Meilisearch binary from `MEILI_BIN` (default: `meilisearch` on the `PATH`).
`DocRegistryConsistencyTest` fails when the tool headings or tool count in the generated `docs/mcp_tools_overview.md`, the tool tables or count in README.md and the count in DESIGN.md differ from
`mcp_tool(true)` in `commands/groups/*.def`: update the docs together with a command change.

`HealthEndpointTest` (ticket 3320: token rule, 503 with a dead Meilisearch, no blocking under load) and `StatusJsonTest` need no live Meilisearch and run in `test-fast`.
The Meilisearch HTTP layer (`MeiliHttp`, `MeiliDocuments`, `MeiliIndexAdmin`, `MeiliStats`, `MeiliSearch`, task polling) is tested through `MeiliClient`
against `FakeMeiliServer` (ticket 3340, `src/test/FakeMeiliServer.java`): a scripted JDK `HttpServer` with canned replies per method and path (5xx, 401/403, failed task,
malformed or truncated JSON, slow answer) and a request log. `new MeiliClient(host, key, requestTimeout)` takes a short timeout for the slow-answer tests. These tests need
no Meilisearch and run in `test-fast`; use the fake for any new failure-shape test of the Meili layer. The layer never retries a request itself (the JDK client retries
an idempotent GET once on a dropped connection); a failed answer reaches the caller as an `IOException` that names the host, request and status.

A full run ends with 0 aborted tests; one that aborts is a defect to report, not an expected result.
The load-sensitive tests carry `@Tag("serial")` (see above) and run alone at the end of the full run; when one still fails, rerun that class alone with
`test-one` before you call it a failure. `LYNX_TEST_REPORTS_DIR=<dir>` writes the JUnit XML of a parallel run into one subfolder per test class.

For detailed guidance on writing tests : follow the conventions of the existing tests in `src/test/` (database setup, CLI dispatch, DAL tests).

Documentation links: `python3 scripts/check_doc_links.py` checks the relative links and `#anchors` of all repo Markdown files (GitHub-style heading anchors; code,
external links and build output folders are skipped; exit 1 on a broken link). Run it after moving or renaming docs;
its unit test is `python3 -m unittest scripts/test_check_doc_links.py`.


All tests follow TDD. Write the test first, then the implementation. Tests must be independent and deterministic.

## Licences and third-party notices (ticket 2900)

The repository is under the Business Source License 1.1 (`LICENSE`, own files only; the text outside the Parameters block must stay
byte-identical to the official text, `LicenseFilesTest` checks it). **Every new dependency** (jar, native library, vendored source)
needs all of the following in the same commit:
1. a licence check against the upstream licence text at the pinned version (GPL, LGPL, AGPL or an unknown licence must not be shipped; ask the owner);
2. `VERSIONS.txt` in its folder (version, source URL, sha1/sha256, licence) and its licence and NOTICE files next to it (Tree-sitter: `external/tree-sitter/licenses/`, written by `scripts/build-grammars.sh`);
3. an entry in `THIRD_PARTY_NOTICES.md` (name, version, licence, upstream URL, shipped where, licence file); `LicenseFilesTest` fails when a jar in
   `external/{jline,sqlite-jdbc,jackson,junit-platform}` or a library in `external/tree-sitter/*/MANIFEST.txt` is not named there;
4. a line in `scripts/lib/third_party_files.txt` (read into `THIRD_PARTY_FILES` by `scripts/lib/run_licences.sh`) (shipped as `third-party/<name>` in the jar and in `dist/`); `./run.sh package` runs a package
   check that fails when a listed file is missing from the tarball or the jar, or when `LICENSE` is not the BSL (`./run.sh check-package` runs it alone);
5. an entry in the `prepare-repo` check (it verifies `THIRD_PARTY_FILES` automatically).
Keep a library's own NOTICE files per library: files with the same name in several jars (Jackson `META-INF/LICENSE`, `NOTICE`) overwrite each other in the merged jar.

## Jar packaging (ticket 2890)

`./run.sh package` builds `dist/lynx-index.jar` from the **production sources only**: it compiles the non-test sources
into a fresh directory (not a copy of `build/`, which also holds the default-package test classes), merges the runtime
jars, and adds `sql/`, `command_help/` (the generated extended help texts from `src/resources/command_help/`, ticket 3160; `run.sh build` and `test` copy `src/resources/<folder>/` into `build/` the same way), `skills/`, `docs/reports.md`, `docs/help_topics.md` and `generated/commands.def`. The jar has one manifest of its own,
built from the template `src/META-INF/MANIFEST.MF` (`Main-Class`, `Implementation-Title/-Vendor`,
`Enable-Native-Access: ALL-UNNAMED`); `package` stamps `Implementation-Version` (from `LynxIndexCLI.VERSION`),
`Build-Revision` (git short hash, `-dirty` when tracked files are modified, `unknown` without git) and `Build-Date`
(UTC). The libraries' own manifests are kept as `META-INF/third-party/<lib>-MANIFEST.MF`. `Multi-Release` stays unset
(`META-INF/versions` is removed on purpose). `lynxindex.BuildInfo` reads the manifest for the
version output (second line `build <rev> <date>`, only from the packaged jar).

At its end `package` runs `check-package` (licence files) and the structure check (`scripts/lib/run_package_checks.sh`): the manifest is right and
its version equals `LynxIndexCLI.VERSION`, the jar contains no `*Test*.class` and no JUnit, and `dist/` holds no other `.sh` than the launcher.
`package-local` runs the same check. A case-insensitive plain-text match for "test" on the jar listing also hits the production class
`DbGate$GateStats`; the check uses `Test[^/]*.class`.

## Package contents (ticket 2910)

`dist_files/` is copied as it is into `dist/` and the tarball. It holds `INSTALL.md` and **one** launcher,
`lynx-index.sh` (TUI, one-shot command, `--no-tui`, `--headless` = HTTP MCP without TUI). Do not add a second launcher: a
new start mode becomes a flag of `LynxIndexCLI`. `./run.sh package` and `./run.sh package-local <version>` fail when the package holds another `.sh`.

## Package-local

`./run.sh package-local <version>` stores a release tarball: `<version>` must be `x.y.z` and equal `LynxIndexCLI.VERSION` (it is checked
before the build). It runs `package`, checks the structure and copies `dist/lynx-index-dist.tar.gz` to
`lynx-index-dist-<version>.tar.gz` in `LYNX_RELEASE_DIR` (default `~/lynx_releases`). The CI workflow `.github/workflows/package.yml` calls
`./run.sh package`. The old script `package_local.sh` no longer exists.

## Java package name

The Java package stays **`lynxindex`** (and the `LynxIndex*` class prefix) —
inherited from the predecessor and kept deliberately. Despite the project being
renamed to lynx_index, **do not rename the package, its source path
(`src/lynxindex/`), or the `LynxIndex*` classes.** Only the JTL project
definition file was renamed (`lynx_index.jtlp`); the generated package identity is
unchanged.

## JTL pin

The JTL generator is not vendored; `external/jtl/` is an untracked clone. The commit to use is pinned in the tracked file `external/jtl.pin`
(one 40-hex hash). `./run.sh prepare-repo` clones JTL when it is missing and checks out that commit (`scripts/jtl_checkout.sh [dir]`); an existing
clone is never modified, a different HEAD only prints a warning. To bump: update the clone (`git -C external/jtl pull`), run `./run.sh generate`
and the tests, write the new `git -C external/jtl rev-parse HEAD` into `external/jtl.pin` and commit it with the ticket.

## Release tags

After the release commit is on main, create the local annotated tag with `scripts/tag_release.sh <x.y.z> [commit]` (default HEAD). It refuses
a version that differs from `LynxIndexCLI.VERSION` at that commit or an existing tag, and never pushes: it prints `git push origin v<x.y.z>`, which
you run only when you decide to publish the tag. The helper is tested in `scripts/test_run_sh.py`.

## Versioning

The version is `LynxIndexCLI.VERSION` (`MAJOR.MINOR.PATCH`). Bump it per release:

- **MAJOR**: any change to the database schema.
- **MINOR**: any change in functional behavior visible to the user (tools,
  parameters, output format, search results).
- **PATCH**: non-functional changes (refactoring, docs, tests, build, internal fixes).

A bump resets the lower numbers to 0.

## Ranking regression check (release check, ticket 2970)

When: only for changes that touch ranking inputs: chunking, document fields, Meilisearch settings, search defaults
(`SearchCommand` defaults, matching strategy, collapse). Not for every release. Run it before the release commit.

How (one command, lynx only, plain search, no API calls; about 1 minute on prepared data):

```bash
export MEILI_MASTER_KEY=<key of your scratch Meilisearch>
python3 scripts/competitor_bench/regress.py --home <scratch dir>     # exit 0 = OK, 1 = LOOK, 2 = could not run
```

It starts its own Meilisearch (default port 7790) and lynx MCP servers (7791, 7792) under `timeout 7200`, never 7700, 7701, 7815
or 8765, and never the live index or database. The sets are doxygen, SciFact, kernel (`eval_sets/linux.md`) and CGAL
(`eval_sets/cgal.md`); sets without prepared data are skipped and listed. Data layout, overrides and the baseline are described
in `scripts/competitor_bench/regress.py`. Without `--home` data it prepares doxygen and
SciFact itself (needs `~/repos/doxygen` and the pinned download); kernel and CGAL need the 2701 checkouts and index.

Verdict: `LOOK` when hit@1 dropped by more than 4 points or MRR by more than 0.03 against `scripts/competitor_bench/regress_baseline.json`
on any set. The check is advisory, not blocking. On `LOOK`: look at which queries moved, decide (accept as an intended trade-off,
or fix), and record the decision in the ticket result. Update the baseline only deliberately (`--write_baseline --note "why"`),
and say why in the ticket and in the benchmark document. The baseline guards against drops; never tune queries or ranking to it.

## Next

- [Chapter 04](04-data-layer-and-logging.md): data layer and logging.
- Writing tests: the existing tests in `src/test/` are the templates. Architecture: [DESIGN.md](../../DESIGN.md).
- Back to the [developer manual index](README.md).
