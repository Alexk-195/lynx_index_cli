# 02 Indexing sources

**What you learn here:** how to add a project or git repository as a source, keep it up to date, rebuild the Meilisearch index from SQLite,
shrink and verify it, and list what is indexed.

A **source** is one indexed repo/corpus. Multiple sources can live in the **same**
database + Meilisearch index — `--config` selects the database (`database_name`)
and Meili index (`meili_index_name`); `--source` names the repo within it. Sources
can then be searched independently (`--source x`), all together (omit it), or as a
subset (`--source x,y`). Set `MEILI_MASTER_KEY` if Meili auth is enabled.

## Add a new project (source)

`source_add` indexes a directory that is not in the database yet and remembers it as
that source's root:

```bash
export MEILI_MASTER_KEY=<your-master-key>
./run.sh run --config /path/to/my-project.json \
  source_add /path/to/repo --source myrepo --description "Main application code"
```

`--skip_index true` only registers the source (no walk, nothing sent to Meilisearch); index it
later with `refresh --source myrepo` or auto-refresh.

`source_add_git <url>` does it for a git repository in one step: it clones into
`<base>/<source>`, registers the source, adds an auto-refresh row with update type git
(`--cron` or `--interval`, default `@daily`) and runs the first refresh:

```bash
./run.sh run source_add_git https://example.org/team/project.git --branch main --depth 1 --cron "@daily"
```

The checkout base is `--dir`, else the config key `git_checkout_dir`, else a `repos` folder next to
the database file. Removing the source keeps the checkout folder.

`--description` is optional free text (max 300 characters) that tells agents and
operators what the source contains; `source_list` shows it. Change or clear it
later with `source_set myrepo --description "..."` (empty text clears it).

It refuses a name that already exists (use `refresh` to update it, or `source_remove`
first to rebuild it). `refresh --dir /path/to/repo --source myrepo` does the same
indexing without that check — passing `--dir` for an unknown source creates it too.

## Update a project (directory → SQLite + Meili, in one step)

`refresh` walks a directory, reconciles it into SQLite (adds new files, re-chunks
changed ones, prunes deleted), builds the folder graph, **and pushes the changes to
Meilisearch in the same run**:

```bash
./run.sh run --config /path/to/my-project.json refresh --source myrepo
```

- **Incremental:** re-running `refresh` skips unchanged files (size+mtime, verified
  by CRC32) — they are not re-chunked or re-pushed. Changed files are re-chunked in
  place: chunk ids survive the edit, so Meili documents are overwritten rather than
  deleted and re-added (and chunk UIDs for `read_file_lines` stay valid across refreshes).
- **Self-checking:** every run compares the source's SQLite chunk count against its
  Meilisearch document count and rebuilds the source automatically if they differ —
  so a run that happened while Meili was down, wiped, or restored from an older
  snapshot is repaired by the next `refresh`, with no separate `index_push`.
- **Parallel parsing (`refresh_parallel`, default 2):** a refresh reads, chunks and parses the next files in
  that many extra threads (each with its own parse-worker JVM for the code elements) while one thread writes
  to SQLite in disk order. The result is identical to a serial run (same ids, chunks and elements); only the
  time differs: the Java part of a refresh of a large code base halves at 2 and gains nothing beyond 4, and
  the whole run is then bounded by Meilisearch (measured: `source_add` -24 %, `refresh` -37 % on
  opencv). **Memory:** every extra worker costs about 250 to 275 MB of RAM during the refresh (2 workers
  about +0.5 GB, 4 about +1 GB). `0` or `1` = serial; machines with fewer than 4 cores always run serial.
  Set it in the configuration file (`"refresh_parallel": "2"`, whole number 0 to 16). Sources without
  element parsing (prose) gain nothing. Developers can override it with `-Dlynx.refresh.parallel=N`.
- **Multiple repos in one index:** run `source_add` again with a *different* `--source`
  and directory but the *same* `--config` (e.g. index `linux`, then `opencv`).
- **`--dir` is only needed to create a source:** `refresh --source myrepo` re-reads the
  stored path from the database — no need to repeat the directory on every call.
- **No arguments:** `refresh` (no flags) lists all indexed sources with their paths,
  same as `source_list`.
- **Refresh everything at once:** `refresh_all` reconciles every indexed source in
  turn, reusing each source's stored directory — the same logic as `refresh`, just
  looped. A source whose directory has gone missing is reported as failed and the
  run continues with the rest:
  ```bash
  ./run.sh run --config /path/to/my-project.json refresh_all
  ```
- **Excluding folders:** put a file named `.do_not_index` (contents ignored) in any
  folder and `source_add` / `refresh` / `refresh_all` (and auto-refresh) skip that folder
  and all its subfolders. Files already indexed there are removed from the index on the
  next refresh; delete the marker and refresh again to index the folder. A marker in the
  source's root folder excludes the whole source. VCS directories (`.git`, `.svn`, …),
  non-text files (binary signature such as PDF, NUL character, under 90% printable characters)
  and files over `--max_file_kb` are not content-indexed, but they keep a
  name-only node (state `skipped`) that `search_by_filename` and `list_folder` show with
  `[skipped: BINARY]` or `[skipped: TOO_LARGE]` (tickets 2720, 2930). UTF-16/32 (BOM) and ISO-8859-1 files are indexed: all readers use `TextFileReader.readUtf8` (ticket 2950).
- **`.h` files:** the structural index treats `.h` as C by default. For a C++ source set
  `--h_language cpp` on `source_add` or `source_set` (`--h_language c` or an empty value
  goes back to the default); `source_list --detailed` shows it. With `cpp`, `.h` files are
  parsed as C++ (`cpp@<version>`) instead of C; the next refresh of that source re-parses them.
  `.cpp .cc .cxx .hpp .hh .hxx` are always C++.
- **Go:** `.go` files get structural elements (`go@1`): package (`ns`), `st`, `ifc`, `fn`, `mth` (named by
  receiver type, `pkg.Repo.Find(string)`, pointer or value receiver alike) and `fld`; the `//` comment lines
  directly above a declaration are its doc. Named types that are neither struct nor interface, aliases,
  constants and variables are not elements.
- **Rust:** `.rs` files get structural elements (`rust@1`): `mod` (`ns`), `st` (struct, union), `enm`, `ev`,
  `ifc` (trait), `fn`, `mth` and `fld`. Names start with `crate::` followed by the inline `mod` path
  (`crate::net::Client::connect(&str)`); impl methods are named under the impl's self type (generics and
  lifetimes dropped, trait not part of the name), the `self` parameter is not listed. `///`, `//!` and
  `/** */` comments above an item (attributes may sit between) are its doc. `use`, `const`, `static`,
  `type`, macros, `extern` declarations and local items are not elements.
- **Python:** `.py` files get structural elements (`python@1`): `cls`, `fn`, `mth` (also `@property`, `@classmethod`,
  `@staticmethod`, `async def`) and `fld` (class-level assignment, one per name). Names are relative to the file
  (no module path; the path is on the file node): `Client.connect(str, float)`, nested `outer.inner(x)`. Parameters are
  the annotation when present, else the parameter name (`f(a, int, *args, **kw)`), `self`/`cls` of a method is not
  listed; `return_type` is the `->` annotation (NULL when none). The docstring (first string literal of the body, not a
  comment) is the doc; it lies inside the element's range (`start_line..end_line` is the whole span). Definitions in
  `if`/`try`/`with` blocks are indexed, lambdas, module-level variables and `self.x` attributes are not elements.
- **JavaScript:** `.js`, `.mjs`, `.cjs` and `.jsx` files get structural elements (`javascript@1`, JSX is part of the
  grammar): `cls`, `fn`, `mth`, `ctor`, `prp` (getter, setter) and `fld` (class field). It shares its walk with the
  TypeScript extractor, but without types: parameters are listed by name (`Client.connect(addr, {...}, cb)`: defaults
  dropped, `...rest` kept, a destructured parameter is `{...}` or `[...]`) and `return_type` is NULL (a constructor keeps
  its class name). A `const`/`let`/`var` arrow function or function expression directly in the file is an `fn`; a class
  field holding one is an `mth`. A `/** */` JSDoc comment above the declaration is its doc. CommonJS assignments
  (`module.exports = ..`, `exports.name = function`, `Foo.prototype.bar = ..`), nested functions and anything inside a
  function body are not elements. Files with a line over 20,000 bytes (minified bundles) or over 512 KB are recorded as
  failures, not parsed.
- **Kotlin:** `.kt` and `.kts` files get structural elements (`kotlin@1`): `ns` (package), `cls` (class, data/sealed/value
  class, object, companion object), `ifc`, `enm`, `ev`, `ctor` (primary and secondary), `fn` (top-level), `mth` and
  `prp` (property, also a `val`/`var` constructor parameter). Names are package plus nesting
  (`com.example.User.Factory.make(Int)`); an extension function or property is named by its receiver
  (`String.shout(Int)`, `List<T>.second()`); parameters are types as written (`vararg String`, `(Int) -> Unit`).
  `return_type` is the declared type as written, NULL when inferred. A KDoc `/** */` above the declaration is its doc.
  Local functions and classes, object expressions, getters/setters, `init` blocks and `typealias` are not elements.
- **TypeScript and TSX:** `.ts` (also `.d.ts`, `.mts`, `.cts`) files get structural elements as `typescript@1`, `.tsx`
  files as `tsx@1` (one extractor, the grammars differ only in JSX): `cls`, `ifc`, `enm`, `ev`, `ns` (`namespace`,
  `declare module 'x'`), `fn`, `mth`, `ctor`, `prp` (interface property, getter, setter) and `fld` (class field,
  constructor parameter property). Names use dots (`Net.Http.Req`, `Client.connect(Array<T>, Opts)`: parameter types as
  written, no names); `return_type` is the annotation (NULL when none). A `const` arrow or function expression at the top
  level of a file or namespace is an `fn`; a class field holding an arrow function is an `mth`. A `/** */` comment above
  the declaration (above `export` and decorators) is its doc. `type` aliases, imports, calls such as
  `React.memo(() => ..)` and anything inside a function body are not elements.
- **Single file:** `index_file /abs/path/file.c --source myrepo` — writes the file's
  chunks to SQLite **and pushes them to Meilisearch** in the same run (stale documents
  for that path are deleted first). Pass `--push false` to write SQLite only, then run
  `index_push` (below) when you want it in Meili. If Meilisearch is unreachable the SQLite
  write still stands and a warning points you at `index_push`.

## Reindex Meilisearch from SQLite

SQLite is the source of truth; the Meili index is rebuildable. `index_push` deletes a
source's docs and re-pushes all its current chunks from SQLite, polling until Meili
confirms. `refresh` detects and repairs that drift on its own, so reach for
`index_push` when you want an unconditional rebuild — after `index_file --push false`,
after changing index settings, or for a source you are not refreshing:

```bash
# one source:
./run.sh run --config /path/to/my-project.json index_push --source myrepo
# every source in this index:
./run.sh run --config /path/to/my-project.json index_push
```

## Compact the Meilisearch index

Bulk loads leave freed pages in the Meilisearch files (file larger than the used size; the `status`
line "Meilisearch size" shows both). `index_push` (all sources, or more than 10% of the index) and
`refresh`/`source_add` (a push of more than 10% of the index documents) compact automatically
and print the size before and after. For an index loaded earlier, run it by hand (CLI only, not MCP,
needs free disk of about one index, search results unchanged):

```bash
./run.sh run --config /path/to/my-project.json compact
```

## Grep trigram index

Since 10.0.0 (schema v23) `refresh` also maintains a sidecar trigram index of the file content next to the database
(`<database_name>.grepidx/`), the basis for fast `search_regex`: since 10.1.0 `search_regex` asks it which files can contain a literal of 3+ bytes (10.1.1: or an alternation of them) and reads only those (rare identifier
on a kernel-size source in tens of ms). Every row is still verified on the file on disk; the index reflects the last refresh, so text
added to a file since then may be missed until the next refresh: `search_regex ... --index false` scans every file on disk.
Since 10.2.0 the server and the TUI read the index files once in the background at start (`grep_index_warmup`) so the first grep is not cold.
It is derived and rebuildable; the first `refresh` of a source builds it (one full read), later refreshes update it from the
bytes they already read. A MAJOR upgrade migrates the database by itself on the next start. Inspect and repair it with the
CLI-only admin command (details: `docs/grep_index.md`):

```bash
./run.sh run --config /path/to/my-project.json index_regex status
./run.sh run --config /path/to/my-project.json index_regex verify --fix
```

## Verify

```bash
./run.sh run --config /path/to/my-project.json source_list
# SOURCE  DESCRIPTION
# myrepo  Main application code

# Add --detailed for the remaining columns: path, revision, recursive flag,
# size limit and h_language (no file/chunk counts - use `status --details` for those).
./run.sh run --config /path/to/my-project.json source_list --detailed
# SOURCE  DESCRIPTION          PATH           REVISION  RECURSIVE  MAX_FILE_KB    H_LANGUAGE
# myrepo  Main application...  /path/to/repo  a1b2c3d   yes        512 (default)  c (default)

./run.sh run --config /path/to/my-project.json \
  search "<query>" --source myrepo
```

## Next

- [03 CLI and TUI](03-cli-and-tui.md): the TUI, one-shot commands and headless mode.
- See also: [auto refresh](../auto_refresh.md), [grep index](../grep_index.md), [index size](../index_size.md), [manual index](README.md).
