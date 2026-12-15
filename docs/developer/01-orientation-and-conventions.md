# 01 Orientation and conventions

**What you learn here:** where to find what in the repository, the conventions for new folders and files (`.folder_purpose.md`, `@file_purpose`,
`@keywords`), file and project naming, code style, how to read big files cheaply, and the commit rules.

## Where is what

Run `./context.py` first and read its output (exit code 0 is required; it also reports hygiene findings such as oversized files (`.md` over 20 KB: split byte-exact at a heading into `<name>_part2.md`, ... or add a `.skip_for_context` side file) or missing
purpose lines). It prints the folders and files with their purpose. Then read [DESIGN.md](../../DESIGN.md), section 0
"Orientation" (architecture and locked decisions; it is not repeated in this handbook). Lasting decisions are in [MEMORIES.md](../../MEMORIES.md), the rules for AI coding agents in
[CLAUDE.md](../../CLAUDE.md), the entry point of this handbook in [CONTRIBUTING.md](../../CONTRIBUTING.md).

### Creating new folders
If you create a new folder add also a file named `.folder_purpose.md` to the folder. 
In the first line add a meaningfull title what the folder is for, start the line with "#".
Optionally add more description below

## Creating new files
If you create a source code file or a script and the language supports comments, add a comment line with `@file_purpose` tag following file purpose. Put this line as first or second line if possible or somewhere in first 20 lines.

Right below the `@file_purpose` line — the next line, or close to it — add a second comment line with a `@keywords` tag followed by keywords that are **unique to this file**: the identifiers, domain terms, endpoints, table names, and concepts someone would search for to land exactly here.

```java
// @file_purpose Thin HTTP client for Meilisearch: index config, document push, filter-delete.
// @keywords meilisearch taskUid documentAdditionOrUpdate delete-batch facetDistribution searchableAttributes filterableAttributes rankingRules
```

The point is retrieval: a full-text index (this project's own `search`) and the shell's plain pattern-matching tool both match a dense line of distinctive terms far better than they match prose, so `@keywords` is what makes a file findable by someone who does not yet know its name. That only works if the terms are *discriminating* — prefer specific spellings, symbol names, and the vocabulary a caller would use, including expansions of abbreviations that appear only in code (`fts` → `full text search`). Leave out words that half the repository shares (`java`, `class`, `file`, `helper`, `util`); a keyword that matches everywhere ranks nothing.

**When to write it:** on creation, and on modification when the file has no keyword line yet or has outgrown the one it has. Files are not backfilled just for the sake of it — the line is added as files are touched anyway.

**Not in generated files:** the command classes under `src/lynxindex/commands/` have their header written by `commands/commands.jtl`, so a keyword line added there is silently dropped by the next `./run.sh generate`. Leave those headers alone; their searchable text is the `description` in `commands/groups/*.def` and the long description in `commands/docs/<hotword>.txt`.

**Agents:** delegate this to the `keyword-tagger` subagent (it runs on Haiku), passing the files you created or changed; do not write the keyword lines inline.

If you create a md documentation file, put a meaningfull title in first line starting with"#"

### File naming conventions

- Java source files: `PascalCase.java`
- Test files: must end with `Test.java`, located in `src/test/`
- Shell scripts: `snake_case.sh`
- Markdown docs: `snake_case.md` for new single files; the chapters of the manuals are numbered kebab-case (`docs/manual/01-install-and-start.md`,
  `docs/developer/01-orientation-and-conventions.md`); the older kebab-case docs (`docs/adding-mcp-to-cli-repl.md`,
  `delegation-lessons.md`, `experiments-2026-06.md`, `kernel-corpus-runbook.md`, `tester-eval-lessons.md`) keep their names
  (renaming would break links; no rename required)

### Code styling

- Java: standard Oracle style, 4-space indent
- First line of every Java file: single-line comment with `@file_purpose` describing the class, immediately followed by a `@keywords` line carrying the terms unique to that file (see *Creating new files*)
- Document non-trivial code with javadoc style
- Tests use JUnit 5 with `@TempDir` for temporary file/database cleanup; always close `Database` in `@AfterEach` (the static singleton leaks across test classes if left open)

### Adding a configuration key (typed configuration, ticket 3330)

Configuration keys live in `configs/config.def`; `LynxIndexConfiguration.java` is generated from it by `configs/configs.jtl` (`./run.sh generate`, never edit the class).
Every key has three parameters: `key("<default>", "<description>", "<type>")`. The JSON file stays flat with string values (a bare number or true/false in a hand-edited file is read as its text).

- Types: `int` and `long` with an optional range (`int:1`, `int:0:65535`, `long:0`; both bounds optional), `bool` (True/False in any case), `string`, `path` (a text that may be relative to the database folder; only a NUL character is invalid), `enum:a|b|c` (case-insensitive, the accessor returns the spelling of the def).
- The default must itself be valid for the type (checked when the class loads). Describe in the description what 0 or `None` means.
- The generator emits the string field `<block>_<name>` (unchanged, still what the JSON file and tests set), a typed accessor `get_<block>_<name>()` and the entry in `specs()` and `validate()`. Read the key in code ONLY through the accessor
  (`config.get_meili_batch_size()`, `config.get_mcp_http_enabled()`); never call `Integer.parseInt` or `ConfigValues.isTrue` on a key. An accessor never throws: a bad or out-of-range value answers the default.
- `validate()` lists every bad value with its key (`ConfigSpec.Issue`: key, value, problem, fallback) and every unknown key of the file. `CliBase` logs each bad value once at startup, `status` prints the "config" section and the JSON variant has a `config` object; a bad value is a warning, never an error.
- A key that is removed keeps loading: add its prefix to `REMOVED_KEY_PREFIXES` in `configs/configs.jtl` (like `question_search_`) so old files give one warning and no unknown-key noise.
- A new key needs a test in `ConfigTypedTest` only when it introduces a new rule; the generic tests already cover every spec (valid default, every type).

### Outline tool (read big files cheaply)
Before reading a large file, print its outline: `scripts/outline.py [--all] [--no-lines] [--undocumented] FILE_OR_DIR...`
(directories are walked recursively). It lists types/functions with line range, signature and the summary comment
(or `[no comment]`), typically 10-30 % of the file size; then read only the needed part with offset/limit.
- `.java`: custom javadoc doclet `scripts/outline/OutlineDoclet.java` (private members, records, constants, fields, `// ===== Section =====` banners).
  Compiled on demand into `build/outline-doclet/` (only when the source is newer); classpath from `./run.sh classpath`. If javadoc fails for a file, a ctags outline is printed with a one-line note.
- `.py .sh .md .c .h .cpp .js .ts .go .rs`: universal-ctags (`sudo apt install universal-ctags`) plus comment extraction (docstring, `#`/`//` block above). `.def`: group/command with description.
- `--undocumented` prints only symbols flagged `[no comment]`; `--no-lines` drops the line column; `--all` adds fields/locals (ctags files).
- Tests: `python3 -m unittest scripts/test_outline.py`.

### Naming

The project is called **lynx_index**.

- Identifiers / display name / config defaults: `lynx_index`.
- File names / jar / launcher scripts / archives: `lynx-index` (`lynx-index.jar`,
  `lynx-index.sh`, `lynx-index-dist.tar.gz`; default DB `lynx_index.db`). `lynx-index.sh` is the only launcher
  (`--headless` = HTTP MCP without TUI, ticket 2910); the STDIO launcher `lynx-index-mcp.sh` was removed in
  2.6.0 (ticket 1981) and `lynx-index-mcp-http.sh` in 8.2.1; MCP is HTTP only.
- JTL project file: `lynx_index.jtlp`.
- Unchanged on purpose: the Java package `lynxindex` (`src/lynxindex/`) and the `LynxIndex*` classes.
- Older text (`docs/design_history.md`) calls the
  project `lynx_find` (and the launchers `lynx-find-mcp*.sh`); it is kept as written.
- Since 2.1.0 (ticket 1942) the persisted defaults are renamed too: Meilisearch index `lynx_index`, log file
  `lynx_index.log`, MCP serverInfo name `lynx_index`. `refresh` prints a warning when the default index
  `lynx_index` is missing but a legacy `lynx_find` index exists (`LegacyIndexNotice`). The kernel setup keeps
  its explicit index `lynx_find_kernel` (an index name is data, not renamed).

## Commits

- Ticket numbers (`ticket 3330`, `2910`, ...) in comments and docs are version markers from the project's work log: they say in which change something appeared. You do not need the tickets to read the code.
- Commit messages: a short imperative subject line, then the reason of the change.

## Next

Back to the [developer index](README.md). Continue with [chapter 02](02-commands-and-doc-generation.md) (commands and doc generation).
See also: [CONTRIBUTING](../../CONTRIBUTING.md), [DESIGN.md](../../DESIGN.md).
