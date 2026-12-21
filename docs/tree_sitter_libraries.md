# Tree-sitter native libraries: layout, build script, pins (ticket 2382)

The structural parser (`src/lynxindex/parsing/`, FFM wrapper from #2362) needs `libtree-sitter` and one shared
library per grammar. They are **committed to the repository** (stripped), so a clean checkout runs the tests
without a C toolchain.

## Layout

```
external/tree-sitter/
  PINS.txt                      pinned upstream tag + commit per library (the one place to edit a pin)
  licenses/                     upstream LICENSE of each pinned repository + ICU licence + SOURCES.txt (ticket 2900)
  linux-x86_64/
    libtree-sitter.so           core library
    libtree-sitter-java.so      Java grammar (entry point tree_sitter_java)
    libtree-sitter-c.so         C grammar (entry point tree_sitter_c)
    libtree-sitter-cpp.so       C++ grammar (entry point tree_sitter_cpp)
    libtree-sitter-go.so        Go grammar (entry point tree_sitter_go)
    libtree-sitter-rust.so      Rust grammar (entry point tree_sitter_rust)
    libtree-sitter-python.so    Python grammar (entry point tree_sitter_python)
    libtree-sitter-kotlin.so    Kotlin grammar (entry point tree_sitter_kotlin); pinned to an untagged commit, see below
    libtree-sitter-javascript.so  JavaScript grammar (entry point tree_sitter_javascript), JSX included
    libtree-sitter-typescript.so  TypeScript grammar (entry point tree_sitter_typescript)
    libtree-sitter-tsx.so       TSX grammar (entry point tree_sitter_tsx); same repository and pin as TypeScript
    MANIFEST.txt                file | source repo | tag | commit | sha256, one line per library
```

Other platforms are out of scope: add `<os>-<arch>/` by running the script on that platform.

## Pins

| Library | Repository | Tag | Commit |
|---|---|---|---|
| libtree-sitter | https://github.com/tree-sitter/tree-sitter | v0.27.2 | 3fb7be49145acfb07e33b61ed5689e2b6771b2e9 |
| tree-sitter-java | https://github.com/tree-sitter/tree-sitter-java | v0.23.5 | 94703d5a6bed02b98e438d7cad1136c01a60ba2c |
| tree-sitter-c | https://github.com/tree-sitter/tree-sitter-c | v0.24.2 | b780e47fc780ddc8da13afa35a3f4ed5c157823d |
| tree-sitter-cpp | https://github.com/tree-sitter/tree-sitter-cpp | v0.23.4 | f41e1a044c8a84ea9fa8577fdd2eab92ec96de02 |
| tree-sitter-go | https://github.com/tree-sitter/tree-sitter-go | v0.25.0 | 1547678a9da59885853f5f5cc8a99cc203fa2e2c |
| tree-sitter-rust | https://github.com/tree-sitter/tree-sitter-rust | v0.24.2 | 77a3747266f4d621d0757825e6b11edcbf991ca5 |
| tree-sitter-python | https://github.com/tree-sitter/tree-sitter-python | v0.25.0 | 293fdc02038ee2bf0e2e206711b69c90ac0d413f |
| tree-sitter-javascript | https://github.com/tree-sitter/tree-sitter-javascript | v0.25.0 | 44c892e0be055ac465d5eeddae6d3e194424e7de |
| tree-sitter-kotlin | https://github.com/fwcd/tree-sitter-kotlin | untagged | d6af96d2e23ef0a8ff5ab512864378cf08fba311 |
| tree-sitter-typescript (two libraries: typescript, tsx) | https://github.com/tree-sitter/tree-sitter-typescript | v0.23.2 | f975a621f4e7f532fe322e13c4f79495e0a7b2e7 |

**Two libraries from one pin (#2530).** The tree-sitter-typescript repository holds two grammars in the
subdirectories `typescript/` and `tsx/` (each with its own `src/parser.c` and `src/scanner.c`; their scanners include
`common/scanner.h` by relative path). `PINS.txt` has one line for the repository; `scripts/build-grammars.sh` builds
`libtree-sitter-<subdirectory>.so` for every subdirectory that has `src/parser.c` when the repository root has no
`src/parser.c`, and writes one `MANIFEST.txt` line per library (same repository, tag and commit on both lines).
Grammars at the repository root are built exactly as before (verified by SHA-256: the other libraries did not change).
`TreeSitterLibrariesTest` accepts a pin without a library of its own name only for repositories listed in its
`MULTI_GRAMMAR` map and checks both manifest lines.

**Kotlin: choice of fork and an untagged pin (#2432).** Two repositories (three candidates) were compared on the 1,255 `.kt`/`.kts` files of
a local directory of the coding-agent repositories (all below 512 KB; same libtree-sitter, a C harness counting files whose tree has an error node,
parse time about 1.6 to 1.8 s each; every candidate is ABI 14):

| Candidate | State | Files with parse errors |
|---|---|---|
| `fwcd/tree-sitter-kotlin` tag 0.3.8 (2024-08) | newest tag; 166 commits behind its HEAD | 118 |
| `tree-sitter-grammars/tree-sitter-kotlin` v1.1.0 (2025-01) | the tree-sitter-grammars org mirror, last commit 2025-01 | 59 |
| `fwcd/tree-sitter-kotlin` HEAD d6af96d (2026-10-31) | actively maintained, scanner fixes since the last tag | **1** |

Chosen: **fwcd/tree-sitter-kotlin at commit d6af96d2e23ef0a8ff5ab512864378cf08fba311**, which has no release tag, so the
`PINS.txt` tag field is the word `untagged`. `scripts/build-grammars.sh` handles that value by fetching the pinned commit directly
(`git fetch --depth 1 <repo> <commit>`) instead of cloning a tag; the commit is still the single thing verified. The manifest
line carries `untagged` as tag. When upstream releases a tag at or after this commit, replace `untagged` by the tag and the commit by its
peeled commit and bump `KotlinElementExtractor.PARSER_VERSION`. The library is large (6 MB stripped: the grammar has big
parse tables), the largest in the directory. Rule names of this grammar: `class_declaration` for class, interface and enum (`enum`
and `interface` are keyword tokens), `simple_identifier`, `receiver_type`, `function_value_parameters`, `property_declaration`;
KDoc is `multiline_comment`.

`PINS.txt` is authoritative; this table is a copy. `TreeSitterLibrariesTest` checks that the manifest agrees
with `PINS.txt` and that every committed library has the SHA-256 recorded in `MANIFEST.txt`.

## Update procedure (change a pin or add a grammar)

1. Edit `external/tree-sitter/PINS.txt` (for a new grammar add a line; the script builds `src/parser.c` and
   `src/scanner.c` if present).
2. Run `scripts/build-grammars.sh` (needs `git` and `cc`). It clones each repo at the tag, verifies the tag
   resolves to the pinned commit, builds, runs `strip --strip-unneeded`, and rewrites the libraries and
   `MANIFEST.txt` for the current `<os>-<arch>`.
3. Commit the libraries, `MANIFEST.txt`, `PINS.txt` and `licenses/` **together**, so a reviewer can see what a binary change is.
   The script also copies `LICENSE` of every pinned repository to `external/tree-sitter/licenses/<repo>-LICENSE` (the MIT notices that
   must ship with the compiled libraries; `tree-sitter-ICU-LICENSE` from `lib/src/unicode/LICENSE` of the runtime) and writes `SOURCES.txt`
   (licence, copyright, URL at the pinned commit, sha256). For a new grammar check its licence first (not MIT-like or unknown: do not ship it, ask the owner),
   look for third-party code in its `src/` (a different copyright or licence comment), and add it to `THIRD_PARTY_NOTICES.md`.
4. **A changed pin is a reason to bump the parser version** (#2381): element rows extracted with another
   grammar are not comparable, so indexed sources must be re-parsed.

   Note: `libtree-sitter.so` is not byte-reproducible (a rebuild from the same pin has another SHA-256), and the
   same holds for the C++ grammar (`libtree-sitter-cpp.so`, found with Go, #2510); Java, C, Go, Rust, Python, JavaScript, Kotlin, TypeScript and TSX came out identical or were new.
   When only a grammar was added, put every unchanged committed library back (`git checkout -- <file>`; check each
   with `sha256sum` against the old manifest) and restore its old SHA-256 in the manifest line, so binaries do not
   churn (done for C++ in #2500, for core and C++ in #2510 and again for core and C++ in #2520, #2530, #2540, #2431 and #2432; the Go, Java, C, Rust and TypeScript/TSX
   libraries came out identical every time).

## Checklist for adding a language (template: C++, #2500; used for Go, #2510, Rust, #2520, TypeScript/TSX, #2530, Python, #2540, JavaScript, #2431 and Kotlin, #2432)

Naming rule: the grammar library is `lib<entry point with - for _>.so`, so entry point `tree_sitter_cpp` is
`libtree-sitter-cpp.so` (`tree_sitter_tsx` is `libtree-sitter-tsx.so`). (TypeScript has two grammars in one repository
and is built by a per-subdirectory rule in the script, see "Two libraries from one pin"; the loader rule holds for both.)

1. `external/tree-sitter/PINS.txt`: one line `tree-sitter-<lang> | repo | released tag | commit` (peeled commit:
   `git ls-remote --tags <repo>`; the script verifies tag and commit). Pick the released tag with
   `git ls-remote --tags <repo> | sed 's|.*refs/tags/||' | grep -v '\^{}' | sort -V | tail`: the plain list is sorted as text.
   A grammar whose useful fixes are not in any release tag may use the tag value `untagged` (Kotlin, #2432, see "Pins"): the script then fetches the pinned commit.
   For an annotated tag (Python v0.25.0 and JavaScript v0.25.0) the commit is the `^{}` line of `git ls-remote --tags`, not the tag object's own line.
2. `scripts/build-grammars.sh`: nothing to change (it loops over PINS.txt). Run it, then restore every unchanged
   library (`libtree-sitter.so`, and `sha256sum` each other one) and its manifest SHA-256 (note above), and commit `libtree-sitter-<lang>.so` + `MANIFEST.txt` + `PINS.txt` together.
3. `TreeSitter.java` + `TsParser.java`: `loadXLanguage()` (one line over `loadGrammar("tree_sitter_<lang>")`) and `TsParser.forX()`.
4. New `parsing/<Lang>ElementExtractor.java`: pure (no DB imports), `PARSER_VERSION`, `ExtractionException`, `extract(byte[], ParseDeadline)`
   and `extract(TsParser, byte[], ParseDeadline)` that calls `deadline.check()` in every loop.
5. `ParserRegistry.java`, the registration point: a `<LANG>_PARSER_VERSION` alias of the extractor constant, an `Entry`
   constant (language, entry point, `<lang>@<n>`, extensions), the entry added to `ALL`, and the extractor added to
   `EXTRACTORS`. `forPath`, `hasExtractor`, `ElementIndexer` (dispatch by language), `Reconciler.backfillElements`
   and the first-deploy backfill need no change. `.h` is the only extension decided by a source setting
   (`h_language`); a new language that shares an extension would need a similar rule in `forPath`.
6. Tests: extractor test (sample, qualified names, docs, uniqueness over a real tree named in the test), `ParserRegistryTest`
   (extensions, names, `hasExtractor`), `ElementIndexerTest` (rows + parser name), `TreeSitterTest` (library list and a grammar smoke
   test), `TreeSitterLibrariesTest.everyRegisteredParserHasItsGrammarInTheManifestAndAsFile` (add the entry to its list).
   `TreeSitterLibrariesTest` otherwise derives everything from `PINS.txt`/`MANIFEST.txt`; a repository with several grammars
   (one pin, several libraries) must also be added to its `MULTI_GRAMMAR` map, and each grammar needs its own registry entry
   (TypeScript and TSX share one extractor and one `PARSER_VERSION`, so a rule change bumps both parser names).
7. Docs: this file (layout and pins table), README if user visible, `docs/schema.md` only for schema changes.
   A language whose grammar is close to an existing one can share the walk instead of copying the helpers (JavaScript, #2431:
   `JavaScriptElementExtractor` is a thin class with its own javadoc and `PARSER_VERSION` over a `js` mode of the TypeScript
   walk; a change of the shared walk can change both languages, so bump both versions then).
8. Dogfood: refresh a small tree of the language and query `elements`; `./run.sh package` already copies the whole platform directory.

## How the JVM finds the libraries

`TreeSitter.libraryDir()` reads the system property `lynx.treesitter.dir`; without it the default is
`external/tree-sitter/<os>-<arch>` relative to the install (the directory above `build/`, or the directory of
the jar).

- `./run.sh` (build, test targets, `run`) passes `-Dlynx.treesitter.dir=external/tree-sitter/<os>-<arch>`;
  override the directory with the environment variable `LYNX_TREESITTER_DIR`.
- `./run.sh package` copies the build platform's directory to `dist/external/tree-sitter/<os>-<arch>/` (plus
  `PINS.txt` and `licenses/`; the licences are also in the jar as `META-INF/third-party/tree-sitter/`); `lynx-index.sh` passes that directory to the JVM (also overridable
  with `LYNX_TREESITTER_DIR`).

## Missing libraries

If `libtree-sitter` is not in the directory, element indexing is disabled: `refresh` (every source refresh)
calls `TreeSitter.checkAvailableOnce()`, which logs one WARNING line per JVM
(`Tree-sitter libraries not found in <dir>; element indexing is disabled`) and refresh completes normally
(`TreeSitterMissingLibraryTest`). Using the wrapper directly with a missing file throws `TreeSitterException`
naming the path.

## Parse bounds (ticket 2453)

A native parse can be slow on pathological input (random token soup costs 18 to 20 ms per KB; the slowest real source
file takes about 150 ms) and the Java walk over a flat tree can be slow too. Element indexing therefore bounds every
file; a file that hits a bound is a per-file failure recorded in `parsed_files.error` (no elements, refresh continues,
not retried until the file or the parser version changes). Config keys (section `element` in `configuration.json`,
fields `element_*`; `0` disables a bound):

| Key | Default | Error recorded |
|---|---|---|
| `element_parse_timeout_ms` | 5000 | `parse timed out after N ms` |
| `element_max_file_kb` | 512 | `file too large for element parsing` |
| `element_max_line_bytes` | 20000 | `line too long` |

- **Deadline.** One `ParseDeadline` per file covers the native parse and the extraction. `TsParser.parse(bytes, deadline)`
  binds `ts_parser_parse_with_options` with a `TSInput` read upcall and a `TSParseOptions.progress_callback` that returns
  true (cancel) once the deadline has expired; the parse then returns NULL, the parser is `ts_parser_reset` and stays
  usable. The extractors (`extract(bytes, deadline)`, `extract(parser, bytes, deadline)`) call `deadline.check()` in
  their loops (flatten, member, enumerator, top-level, body scan); `extract(bytes)` keeps working without a deadline.
  The deadline object is a pure value (no DB, no logging); `ElementIndexer` turns the exception into the failure.
- **Limits** are checked before anything native runs (`ElementLimits.violation`): size first, then the longest line.
  The size default equals the default per-source `--max_file_kb` (512 KB), so by default nothing new is skipped.
  A source refreshed with a larger `--max_file_kb` raises the parse exposure (peak RSS at 5 to 7 MB was 390 to 920 MB,
  and parse time grows with the input): lower `element_max_file_kb` to keep elements bounded independently of the
  chunk indexing limit. Files indexed with elements before the limit existed keep their rows until they change.
- **StackOverflowError** (about 5,000 nested classes or blocks) is caught by `ElementIndexer`, also when it is wrapped
  in a `TreeSitterException`, and recorded as `nesting too deep for element extraction`.
- A native crash is not covered by these bounds: the crash marker (#2451) ends a crash loop and the parse worker below
  (#2452) contains the crash itself.

## Parse worker process (ticket 2452)

A SIGSEGV or abort in libtree-sitter, a grammar or the FFM struct handling cannot be caught in the JVM. By default
(`element_parse_mode=process`) every refresh therefore parses in a **long-lived child JVM** and the server only
supervises it. `inprocess` parses inside the server JVM (the pre-#2452 behaviour, also the test seam: injected
extractors always run in-process).

| Key | Default | Meaning |
|---|---|---|
| `element_parse_mode` | `process` | `process` or `inprocess` |
| `element_worker_timeout_ms` | 10000 | hard per-file deadline: no reply by then, the worker is killed (`destroyForcibly`) and the file is recorded `parser timed out (killed after N ms) while parsing this file`. Larger than `element_parse_timeout_ms`, which is the cooperative deadline inside the worker (0 = no hard deadline) |
| `element_worker_max_crashes` | 5 | crash storm guard: after this many deaths in one refresh, element indexing stops for the rest of that refresh (one SEVERE log line, the refresh summary shows `skipped=N`); skipped files get no row and are retried by the next refresh (0 = no limit) |
| `element_worker_xmx_mb` | 512 | `-Xmx` of the worker, so a pathological file cannot starve the server |
| `refresh_parallel` | 2 | number of extra workers (and prefetch threads) of one refresh, 0 or 1 = serial, serial below 4 cores; each worker JVM costs about 250 to 275 MB RSS (the heap cap above is not reached). `element_worker_max_crashes` counts the deaths of all workers of the refresh together |

- **Roles.** `ParseWorkerPool` (supervisor, in the server) spawns `ParseWorkerMain` lazily on the first parse of a refresh,
  keeps it for the whole refresh and ends it when the refresh ends (`ElementIndexer.close()` in `SourceRefresher`).
  The worker only parses and extracts; every database write (the #2451 marker, success, failure) stays in the supervisor
  and the one gated connection. The worker command is
  `java --enable-native-access=ALL-UNNAMED -Xmx<n>m -XX:-CreateCoredumpOnCrash -XX:+DisplayVMOutputToStderr
  -XX:ErrorFile=<logdir>/hs_err_parser_%p.log -Dlynx.treesitter.dir=<dir> -cp <classpath> lynxindex.parsing.ParseWorkerMain`.
  `<logdir>` is the directory of the active log file (else the temp directory); the worker's stderr goes to
  `parser_worker.log` there.
- **Classpath and library directory.** The child gets the location of the lynxindex classes (the `build/` directory,
  the dist `lynx-index.jar` or the test build directory) followed by the parent's `java.class.path`, and the parent's
  `TreeSitter.libraryDir()` as `-Dlynx.treesitter.dir`. That covers `./run.sh` (build dir plus jars), the packaged dist
  (the launchers pass the jar; the directory is `dist/external/tree-sitter/<os>-<arch>`, also derived from the jar
  location) and the tests (the JUnit console launcher's own class path is only its jar, the code location supplies the
  compiled classes). Checked with an unpacked `dist/` and `java -cp dist/lynx-index.jar` from another directory, with and
  without `-Dlynx.treesitter.dir`.
- **Protocol** (`WorkerProtocol`): binary, length-prefixed, over stdin/stdout. Request: frame length, language, cooperative
  timeout, file bytes. Reply: magic, status (ok, timeout, deep nesting, error), element rows. Strings are an int length plus
  UTF-8 (never `writeUTF`: it is limited to 64 KB and a real qualified name had 104 KB). The magic number lets the
  supervisor recognise text a dying JVM writes to stdout as a crash. stdin EOF makes the worker exit, so it never outlives
  the server. The worker moves `System.out` to stderr so stray prints cannot corrupt the stream.
- **Failure handling.** End of stream without a reply is `parser process crashed (exit N) while parsing this file; see
  <hs_err path>` (exit 134 with core dumps on, 1 with `-XX:-CreateCoredumpOnCrash`, 137 after our kill); the hs_err path
  is named when the JVM wrote one. The message goes to `parsed_files.error` (the #2451 marker is overwritten), a respawn
  follows lazily and the next file continues. A later refresh does not retry the file (same parser id) until the file or
  the parser version changes. Worker heap exhaustion is reported as `parser process ran out of memory (heap cap)`.
  The worker's own timeout, stack overflow and extractor exceptions come back as statuses and are recorded exactly like
  the in-process path (no death, no respawn).
- **Fallback.** If the worker cannot be started or never says ready, the refresh logs one WARNING and parses in-process
  for the rest of the run.
- **Tests.** `ParseWorkerMain` has test-only hooks, active only with `-Dlynx.parseworker.test_hooks=true` in the child
  (production never passes it): a file containing `LYNX_TEST_CRASH` makes the child JVM die with a real SIGSEGV (hs_err
  written), `LYNX_TEST_HANG` hangs it, `LYNX_TEST_EXIT` halts it with code 3. They only ever run in the child, never in
  the test JVM (`ParseWorkerPoolTest`, `ElementWorkerContainmentTest`; a fake worker class `FakeParseWorker` covers death,
  hang, garbage output, storm and an unstartable worker).

### Cost and the default (ticket 2452)

Measured on this machine (JDK 25, Linux, 12 cores), parse plus extract over files below 512 KB, read in advance, no DB
writes; the in-process figure is the cold first pass (a refresh JVM is cold too), the worker figure includes the spawn:

| Corpus | files | in-process | worker | overhead |
|---|---|---|---|---|
| C/H: `/usr/src/linux-hwe-6.17-headers-6.17.0-23` plus `/usr/src/amdgpu-6.16.13-...` (read-only; no kernel checkout exists here) | 13,367 | 11.21 s | 11.84 s | +5.6 percent |
| Java: all `~/.gradle/**/*-sources.jar` extracted | 1,887 | 2.04 s | 2.22 s | +8.6 percent |

First reply of the worker (spawn, JVM start, class load): 150 to 170 ms, once per refresh. The overhead is under the 15 percent
the ticket allows (a 92,756-file backfill, about 80 s in-process, costs about 5 s more), so the **default is `process`**.
Against a warmed in-process JVM the difference is larger (10.5 s vs 11.8 s), but a refresh is not warm. Set
`element_parse_mode` to `inprocess` to take the time back at the price of crash containment.
