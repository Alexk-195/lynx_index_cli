# lynx_index detail topics

The texts behind `help(topic="<name>")`. Each `## <name>` section below is one topic; the lynx-search skill
(`help(skill=true)`) points here for the details it leaves out. Topics: problems, limits, exact-text, structure, results, uids, migration.

## problems

Common problems and what to try.

| Symptom | Try |
|---------|-----|
| Too many unrelated hits | Add `source`, `ext` or `include_files` (`type` only if SEARCH_NOTES.md defines it); add one more distinctive identifier |
| No hits | Drop the least specific word; use the identifier spelled as in the code; drop filters |
| Only one kind of file (docs vs code) | `ext` / `include_files`, or `type` if SEARCH_NOTES.md defines it |
| Same file or folder again and again | Keep `collapse=true`; `exclude_files` it (`Documentation/*`, `*_test.c`) |
| Few hits with `include_files` | Raise `max_chunks` (the footer says when the scan cap was hit) |
| Unsure which source holds a term | `search_count(query)` (no `source`), then `search` with the dominant `source` |
| Where is class, function or method X defined? | `search_by_element("X")`, then `read_file_lines` or `read_element("X")` |
| What is in this file / what does class C contain? | `read_outline(path)`; `search_by_element("C", members=true)` |
| Show method M with its doc comment | `read_element("M")` |
| Exact symbol, case-sensitive text or regex | `search_regex(pattern, source=..., fixed=true)`, then `read_file_lines` |
| `search_regex` stopped after N s | Add `source`, use `fixed=true` or a more specific pattern with a literal of 3+ bytes |
| `search_regex` misses text in a file edited a moment ago | `search_regex(..., index=false)` (full disk scan) or wait for the next refresh |
| Need an exact line range | `read_file_lines(path, start_line, end_line)`, not the whole file |
| Hit looks cut off | `read_file_lines(uid, context_lines=30)` or `read_file_lines` with a range around it |
| Not sure what exists | `source_list`, then `list_folder(source=...)` |
| Freshness doubts | `search_recent(source)`, `status` (health and index state) |

## limits

- Results come from the index, which can lag behind the files on disk until the operator
  refreshes it. `status` shows the state.
- The MCP tools cannot index, refresh or change sources; that is done by the operator at the
  prompt. Do not try to work around it by reading the disk when a source is simply not indexed:
  say so.
- Call `help()` for the tool list of the running server. `help(skill=true)` returns the skill file
  verbatim (to save it as a skill). Hosts with MCP skills load it as `skill://lynx-search/SKILL.md`.

## exact-text

Details of `search_regex` beyond the skill.

- `fixed=true` matches a literal substring (no regex escaping needed; the needle may even contain newlines). Without it, `pattern`
  is a Java regular expression matched per line, `ignore_case=true` for case-insensitive.
- Rows are `UID | PATH | LINE | MATCH`, one per matching line (default `limit` 50, ordered by source, path,
  line); `UID` is the file UID `F-...` (the one `search_by_filename` prints). Follow with `read_file_lines(uid=<UID>, start_line=line-5, end_line=line+20)` or `read_outline(uid=<UID>)`. `count=true` gives only counts per source.
- `ext=.c` limits grep to files of one extension (`search_regex("kmalloc_node", fixed=true, ext=".c")`); it also makes the scan faster.
- **When grep is fast:** a literal or identifier of 3 or more bytes (`fixed=true`, or a regex with such a literal such
  as `kmalloc_\\w+` or an alternation `kmalloc_node|kzalloc_node`, also with `ignore_case`) is answered from a trigram index in milliseconds, even unscoped over a large
  corpus. **When it is not:** a regex without a literal (`\\d+`, `a|b`, or an alternation with a branch under 3 bytes), a literal under 3 bytes, a literal that occurs in most
  files with `count=true` (every such file is read), or a source without a complete index: grep then reads every file
  and a huge source is slow, so scope with `source` first. An MCP `search_regex` is stopped after a wall-time bound (60 s by default)
  with a notice and the matches found so far.
- **Freshness:** the index reflects the last refresh. Every row is still verified on the file's current bytes (no false
  rows, deleted files vanish), but a new occurrence in a file edited since the last refresh may be missed until the next
  refresh. For files you just edited use `index=false`: it reads every file on disk (slower).
- Missing files are skipped. No profiling block unless `profile=true`.

## structure

Details of `search_by_element`, `read_outline` and `read_element` beyond the skill.

- Parsed languages: Java, C, C++, Go, Rust, TypeScript/TSX, JavaScript, Kotlin, Python. `kind` = `type`, `callable`, `field` or codes.
- `search_by_element`: `members=true` lists the members of a type (also Go and Rust methods, which live outside the type's braces).
  Macro-style elements such as gtest `TEST(Suite, Name)` are found by their arguments when the name matches nothing else:
  `search_by_element("StartRun")`, `"*StartRun*"` or `"Suite.Name"`.
- `read_outline` prints the header lines `path:` and `uid: F-...` before the tree; `read_element` prints a `uid: F-...` line after the
  header `path:FROM-TO kind name`; `print_line_numbers=false` gives raw text.
- Kind codes in outputs: `cls` class, `ifc` interface, `st` struct (also Go types), `enm` enum,
  `ev` enum value, `mth` method, `fn` function, `ctor` constructor, `fld` field, `prp` property,
  `ns` namespace/package, `hdg` Markdown heading, `cb` code block.
- Names: Java `pkg.Class.m(int)`, Go `pkg.Type.M(string)`, Rust `crate::Type::m(&str)` (`crate` =
  the file, not the real module path), Python `Class.m(int)` (file-relative), C++ `ns::C::m(int)`,
  TypeScript and JavaScript `Ns.Cls.m(string)`, Kotlin `pkg.Cls.m(Int)` (an extension function is named
  by its receiver, `String.shout(Int)`). You rarely need to type them: pass the simple name.

## results

How to read `search` results.

- By default hits are **collapsed to one per file**, `limit` (default 20) counts files. That is
  the right mode for "which files deal with X". Use `collapse=false` when you need every
  matching chunk, for example several places in one big file.
- Collapse works inside a window of `max_chunks` (default 100, max 1000, must be >= `limit`).
  If you get fewer files than `limit`, raise `max_chunks` to look deeper.
- When the window holds more files than `limit`, the result line says so: `20 of 34 files` (exact, the window was
  not full) or `20 of >=34 files` (at least; the window was full or the glob scan stopped, raise `max_chunks`
  or narrow the query). Without more files it stays `N result(s)`; `collapse=false` never shows it.
- `MATCHES` is how many chunks of that file were in the window, not the file's true total.
  Use it as a hint: higher means the file is more about your words.
- The line range of a collapsed hit is that of the file's best chunk only, and so is its `IN` element.
- With `include_files` / `exclude_files`, `max_chunks` is the scan window: chunks are checked
  until `limit` results are found or `max_chunks` were scanned. A footer `File filter: N of M
  scanned chunks matched` shows how many survived; if it suggests raising `max_chunks`, do so
  (up to 1000) before concluding there are no more hits.
- `SNIPPET` is up to 250 characters of the chunk text around the matched terms (one line); if the match was only in the
  path/filename it is the first line of the chunk. For parsed code files the `IN` column holds the element the chunk sits in
  (`kind qualified.name`); an empty cell means no element (plain text, docs, header or import lines).
- Read the snippet before opening anything; often it already answers the question.

## uids

Files and folders have `F-1A2B3`, chunks `C-4D5E6` (shape: `F-` or `C-`, then Base32 characters, the last one a
check character). `search` prints chunk UIDs (`UID`) and file UIDs (`FILE_UID`); `search_by_filename`, `search_recent` and `list_folder` print file UIDs. Pass them as
`uid` to `read_file_lines`, `read_element`, `read_outline` or `list_folder` (`read_file_lines` needs the prefix); use `path`
or `uid`, not both. Copy them exactly: lower case works, a typo gives `invalid UID (probable typo)`. A `C-` UID given to
`read_outline`, `read_element` or `list_folder` uses the chunk's file and the first line of the output says so (`Hint: ...`). `read_outline` on a folder and `list_folder` on a file or chunk show a folder listing after a Hint; `read_element` rejects a folder and a UID given as `name`. A UID is valid only for the database that printed it. After a refresh a chunk UID can
move to other text of the same file or be unknown (`Unknown chunk UID ...`): search again.

Never guess a UID or a path: copy them from a result. Paths are project-prefixed
(`linux/fs/read_file.c`), the first segment is the source name.

## migration

`read_chunk`, `read_file` and `read_lines` were replaced by `read_file_lines` in 9.11.0; the old names answer
`Unknown tool`. A `C-` UID gives the chunk plus context, a path or `F-` UID the file or a range; plain numbers are rejected.

| 9.10.0 | 9.11.0 |
|--------|--------|
| `read_chunk(uid="C-4D5E6")` | `read_file_lines(uid="C-4D5E6")` (now numbered) |
| `read_chunk(uid="C-4D5E6", context_lines=30)` | `read_file_lines(uid="C-4D5E6", context_lines=30)` |
| `read_chunk(uid="F-1A2B3")` (first chunk) | `read_file_lines(uid="F-1A2B3")` (whole file up to 500 lines) |
| `read_file(path="linux/fs/open.c")` | `read_file_lines("linux/fs/open.c")` (numbered, up to 500; `max_lines=0` for all) |
| `read_lines("linux/fs/open.c", 100, 160)` | `read_file_lines("linux/fs/open.c", start_line=100, end_line=160)` |
