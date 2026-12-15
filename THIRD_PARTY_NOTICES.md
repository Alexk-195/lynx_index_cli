# Third-party notices for lynx_index

The Business Source License 1.1 in [`LICENSE`](LICENSE) covers the **own files of lynx_index** only (licensor: cortexit.de). Files under
`external/`, the components listed below and everything they contain keep their own licences. The full licence texts are shipped
with the package: in the repository under `external/`, in the jar as `META-INF/third-party/` (and `META-INF/LICENSE` for
the BSL), in the package directory as `third-party/` and `external/tree-sitter/licenses/`.

This list is an engineering inventory, not legal advice.
A new dependency needs a `VERSIONS.txt`, a licence file, an entry here and an entry in the package check of `run.sh package`
(`docs/developer/03-build-test-release.md`, section "Build system").

## Shipped in the package

### JLine
- File: `external/jline/jline-3.30.17.jar`, version 3.30.17 (includes its `org.jline.jansi` and native helper libraries)
- Licence: BSD-3-Clause, (c) 2002-2023 the original author or authors
- Upstream: https://github.com/jline/jline3 (tag `jline-3.30.17`)
- Shipped: merged into `lynx-index.jar`
- Licence file: `external/jline/LICENSE.txt`, shipped as `third-party/jline-LICENSE.txt`

### sqlite-jdbc (with SQLite)
- File: `external/sqlite-jdbc/sqlite-jdbc-3.51.1.0.jar`, version 3.51.1.0 (Java driver and native SQLite libraries for Linux, Linux-Musl,
  Linux-Android, Mac, Windows and FreeBSD)
- Licence: Apache-2.0; `LICENSE.zentus` BSD-2-Clause, (c) 2006 David Crawshaw. The embedded SQLite is public domain (https://www.sqlite.org/copyright.html).
- Upstream: https://github.com/xerial/sqlite-jdbc (tag `3.51.1.0`)
- Shipped: merged into `lynx-index.jar`
- Licence files: `external/sqlite-jdbc/LICENSE.txt`, `LICENSE.zentus.txt`, `NOTICE.txt`; shipped as `third-party/sqlite-jdbc-LICENSE.txt`,
  `sqlite-jdbc-LICENSE.zentus.txt`, `sqlite-jdbc-NOTICE.txt`
- `org/sqlite/date/*` (in the jar) is code derived from Apache Commons Lang (Apache-2.0, (c) The Apache Software Foundation; the files carry the ASF header, e.g.
  https://github.com/xerial/sqlite-jdbc/blob/3.51.1.0/src/main/java/org/sqlite/date/FastDateFormat.java). sqlite-jdbc does not ship the Commons Lang NOTICE, so neither do we (covered by the Apache-2.0 text above).
- The Windows native libraries (`org/sqlite/native/Windows/*/sqlitejdbc.dll`) are built with mingw-w64 and statically linked against the mingw-w64 runtime. Parts of that runtime
  ask for their copyright and licence notices in binary distributions (https://github.com/mingw-w64/mingw-w64/blob/master/COPYING.MinGW-w64-runtime/COPYING.MinGW-w64-runtime.txt).
  sqlite-jdbc ships no such notice and it is not vendored here; the package ships the DLLs unchanged. Open point for the lawyer.
- Open point: the native libraries include `extension-functions.c` (SQLite contrib file by Liam Healy, functions such as `replicate`,
  `charindex`, `stdev`). The file carries no licence text. It is distributed unchanged by the upstream project.

### Jackson
- Files: `external/jackson/jackson-annotations-2.19.2.jar`, `jackson-core-2.19.2.jar`, `jackson-databind-2.19.2.jar`, version 2.19.2
  (the folder `external/jackson/` holds only Jackson; it was named `external/mcp-sdk/` before ticket 2981)
- Licence: Apache-2.0, (c) 2007- Tatu Saloranta and the Jackson contributors
- Upstream: https://github.com/FasterXML/jackson (tags `jackson-core-2.19.2`, `jackson-databind-2.19.2`, `jackson-annotations-2.19.2`)
- Shipped: merged into `lynx-index.jar`
- Licence and notice files: `external/jackson/LICENSE.txt` (shipped once per library as `third-party/jackson-<part>-LICENSE.txt`), one NOTICE per
  library (`third-party/jackson-annotations-NOTICE.txt`, `jackson-core-NOTICE.txt`, `jackson-databind-NOTICE.txt`)
- jackson-core bundles FastDoubleParser (MIT, (c) Werner Randelshofer), fast_float (MIT, (c) The fast_float authors), fast_double_parser
  (Boost Software License 1.0 per https://github.com/lemire/fast_double_parser/blob/07d9189a8fb815fe800cb15ca022e7a07093236e/LICENSE.BSL, (c) 2022 Daniel Lemire; its NOTICE calls it "BSL License", it is not the Business Source License; the Boost licence needs no notice in binary form) and parts of bigint
  (BSD-2-Clause, (c) 2020 Tim Buktu). Files: `third-party/jackson-core-FastDoubleParser-NOTICE.txt`,
  `jackson-core-FastDoubleParser-LICENSE.txt` (the Apache text as the Jackson jar ships it), `jackson-core-thirdparty-LICENSE.txt` and
  `FastDoubleParser-LICENSE-MIT.txt` (the MIT text from https://github.com/wrandelshofer/FastDoubleParser/blob/522be16e145f43308c43b23094e31d5efcaa580e/LICENSE)

### Tree-sitter runtime and grammars
Native libraries in `external/tree-sitter/linux-x86_64/` (pins in `external/tree-sitter/PINS.txt`, built by `scripts/build-grammars.sh`), shipped in
`external/tree-sitter/<platform>/` of the package. Licence files are in `external/tree-sitter/licenses/` (listed with source URL and sha256 in
`SOURCES.txt`) and in the jar as `META-INF/third-party/tree-sitter/`.

| Library file | Project, version | Licence | Licence file |
|---|---|---|---|
| `libtree-sitter.so` | tree-sitter v0.27.2, https://github.com/tree-sitter/tree-sitter | MIT, (c) 2018 Max Brunsfeld | `tree-sitter-LICENSE` |
| `libtree-sitter.so` (ICU headers `utf8.h`, `utf16.h`, `umachine.h`) | ICU, copied into tree-sitter `lib/src/unicode` | Unicode License (ICU 58 and later), (c) 1991-2019 Unicode, Inc. | `tree-sitter-ICU-LICENSE` |
| `libtree-sitter.so` (`lib/src/portable/endian.h`) | Mathias Panzenboeck | public domain | none needed |
| `libtree-sitter-java.so` | tree-sitter-java v0.23.5, https://github.com/tree-sitter/tree-sitter-java | MIT, (c) 2017 Ayman Nadeem | `tree-sitter-java-LICENSE` |
| `libtree-sitter-c.so` | tree-sitter-c v0.24.2, https://github.com/tree-sitter/tree-sitter-c | MIT, (c) 2014 Max Brunsfeld | `tree-sitter-c-LICENSE` |
| `libtree-sitter-cpp.so` | tree-sitter-cpp v0.23.4, https://github.com/tree-sitter/tree-sitter-cpp | MIT, (c) 2014 Max Brunsfeld | `tree-sitter-cpp-LICENSE` |
| `libtree-sitter-go.so` | tree-sitter-go v0.25.0, https://github.com/tree-sitter/tree-sitter-go | MIT, (c) 2014 Max Brunsfeld | `tree-sitter-go-LICENSE` |
| `libtree-sitter-rust.so` | tree-sitter-rust v0.24.2, https://github.com/tree-sitter/tree-sitter-rust | MIT, (c) 2017 Maxim Sokolov | `tree-sitter-rust-LICENSE` |
| `libtree-sitter-typescript.so`, `libtree-sitter-tsx.so` | tree-sitter-typescript v0.23.2, https://github.com/tree-sitter/tree-sitter-typescript | MIT, (c) 2017 Max Brunsfeld | `tree-sitter-typescript-LICENSE` |
| `libtree-sitter-python.so` | tree-sitter-python v0.25.0, https://github.com/tree-sitter/tree-sitter-python | MIT, (c) 2016 Max Brunsfeld | `tree-sitter-python-LICENSE` |
| `libtree-sitter-javascript.so` | tree-sitter-javascript v0.25.0, https://github.com/tree-sitter/tree-sitter-javascript | MIT, (c) 2014 Max Brunsfeld | `tree-sitter-javascript-LICENSE` |
| `libtree-sitter-kotlin.so` | tree-sitter-kotlin (fwcd), commit d6af96d2e23ef0a8ff5ab512864378cf08fba311 (untagged), https://github.com/fwcd/tree-sitter-kotlin | MIT, (c) 2019 fwcd | `tree-sitter-kotlin-LICENSE` |

Every grammar library also contains the tree-sitter header `parser.h` (MIT, covered by `tree-sitter-LICENSE`).

## Not shipped
- **JTL** (https://github.com/Alexk-195/jtl, MIT, (c) 2024 github.com/alexk195): build-time code generator, cloned by `./run.sh prepare-repo` into `external/jtl/`
  (git-ignored). Not redistributed. The generated Java comes from our own templates.
- **JUnit platform console standalone 1.10.0** (`external/junit-platform/junit-platform-console-standalone.jar`): test runner, EPL-2.0 with parts
  under EPL-1.0, BSD-3-Clause and Apache-2.0. Committed to the repository, not part of the package. Licence file: `external/junit-platform/LICENSE.txt`.
- **Meilisearch** (https://github.com/meilisearch/meilisearch): external search service the user installs. MIT (Community Edition); its Enterprise Edition
  parts are under BUSL-1.1 (Meili SAS). Not bundled or redistributed.
- **Python scripts** (`scripts/`): third-party imports (pandas BSD-3-Clause, tantivy-py MIT, py-tlsh Apache-2.0 OR BSD) are installed by the user with pip, not vendored.
- **Competitor benchmark tools** (`scripts/competitor_bench/install_tools.sh`): downloaded at run time into a user directory, run as separate processes, not linked and not shipped:
  ripgrep (MIT or Unlicense), Go (BSD-3-Clause), Zoekt (Apache-2.0), tantivy-py (MIT) and Typesense (GPL-3.0). No binary of them may be committed.
- **Benchmark datasets** (SQuAD, NarrativeQA, SciFact, FinQA, LegalQuAD) are downloaded at run time; the repository holds only their ids and our own keyword strings
  (`scripts/competitor_bench/keywords/`). Their licences are those of the dataset providers; see each dataset's source.
- **Indexed projects** (for example the Linux kernel, CGAL, OpenCV, Doxygen named in `eval_sets/`) are not part of the repository; the eval sets name file paths and describe them in our own words.
