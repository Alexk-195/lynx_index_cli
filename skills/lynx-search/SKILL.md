---
name: lynx-search
description: Best practice for finding code, docs, books and examples with the lynx_index MCP tools (search, count, search_regex, search_by_filename, search_by_element, read_outline, read_element, read_file_lines, list_folder). Use when answering questions about an indexed codebase or document set, or when a search returns too much, too little or the wrong files.
version: 10.17.0
---

# Searching with lynx_index

**Version check:** this skill's version is the `version` field in the front matter above. Once per session call the MCP
tool `version`; if its MAJOR.MINOR.PATCH differs, this text is outdated: reload it (`skills/get` on hosts with MCP skills,
otherwise `help(skill=true)`) and follow the new text. Skip this when your host loaded the skill from the server over MCP.

lynx_index is a keyword search (Meilisearch, typo tolerant, **no embeddings**). It matches
words, not meaning, so write queries the way the source text is written. The tools are
read-only and return compact hits (path, line range, UID) so you can drill down instead
of reading whole files.

## Your own notes: SEARCH_NOTES.md

If a `SEARCH_NOTES.md` exists next to this SKILL.md, read it before your first search. You (or your project) create and maintain it;
put **all project- or agent-specific notes there, never into this SKILL.md**, which is replaced on update: which source holds what,
query terms and filters that worked or failed, path quirks. When a search took several attempts, add one line on what finally
worked. The notes win on facts about your indexed sources; this file wins on how the tools behave.

## The workflow

1. **Orient (once):** `source_list` shows the indexed sources and what they hold. Use the
   source names in the `source` filter. **Unsure which source holds a term? `search_count(query)`
   first**: it returns the number of matching chunks per source, content type and extension
   (no snippets, cheap), so you can pick `source` / `ext` (and `type`, if SEARCH_NOTES.md
   defines it) before the real `search`.
2. **`search`** with 3-6 keywords. Result columns: `UID | FILE_UID | PATH | LINES | SNIPPET | MATCHES` (`UID` = chunk UID `C-...`, `FILE_UID` = the file's UID `F-...` as `search_by_filename` prints it).
   `SNIPPET` is up to 250 characters around the matched terms. For parsed code files an extra `IN` column follows `LINES`: the
   element the chunk sits in, `kind qualified.name` (e.g. `mth com.acme.Uploader.send(File)`); empty means no element.
3. **`read_file_lines(uid)`** on the best hit (copy the `UID`): the numbered chunk plus context lines (default 10, raise
   `context_lines` if cut off). This is the normal first read.
4. **`read_file_lines(path, start_line, end_line)`** for an exact range, **`read_file_lines(path)`** for the whole file
   (numbered, capped at `max_lines`, default 500; `max_lines=0` for all). `start_line` alone gives 21 lines.
5. **`list_folder(path)`** to see what sits next to a hit.

Never guess a UID or a path: copy them from a result (search prints `UID` = chunk `C-...` and `FILE_UID` = file `F-...`; `search_by_filename`, `search_recent`, `list_folder` print file UIDs). Paths are project-prefixed (`linux/fs/read_file.c`), the first segment is the source name. Pass a UID as `uid` (`read_file_lines` needs the prefix); use `path` or `uid`, not both. After a refresh a chunk UID can be unknown or moved: search again. More: `help(topic="uids")`; renamed tools: `help(topic="migration")`.

## Writing queries

- Use **identifiers and domain terms** that appear in the text: function, class and option
  names, error messages, table names, protocol terms (`kmalloc_node`, `nodes_fts`,
  `ExclusiveBody`). Not whole sentences, not file paths.
- **3-6 words** is the sweet spot. One word is usually too broad; ten dilute the ranking.
- All words should match (`words` rule first), so every extra word narrows. If you get
  nothing, **remove** the least specific word rather than adding synonyms.
- Typos are tolerated. Wildcards are **not** supported in the query (to restrict *which files*, use `include_files` / `exclude_files`).
- There is no term-frequency ranking: 50 mentions do not beat one. Compensate with filters and more distinctive words.
- If the first query misses, vary the **vocabulary** (the name the code uses, not the name you
  would use): `search("mutex lock")` → `search("spin_lock irqsave")`.

## Narrow with filters instead of more words

- **Read the facet line first.** Above `Next:` a search prints e.g.
  `Matches by source (chunks, all matches): linux 812, redis 14 | by ext: .c 700, .h 120`. It counts matching **chunks** of **all**
  matches in the index, not only the listed hits. If most matches sit in another source or extension than your hits, add `source=` /
  `ext=` instead of rewording. Use `search_count` only when the line is absent (with `include_files`/`exclude_files`, `facets=false`,
  or all matches in one source and extension). A weak scoped result (under 3 files) prints `0 in linux. Without the filter: redis 14`:
  retry with the `source=`/`ext=` it names or drop the filter.

- `source` limits to one project: a name, a comma list or a JSON array. An unknown name fails and lists the valid sources.
- `type`: its values are project specific and described in SEARCH_NOTES.md. **Do not set `type` unless SEARCH_NOTES.md states
  which values to use.**
- `ext` (`.c`, `.py`) for a language. `date_after` / `date_before` for recent changes.
- `include_files` / `exclude_files` restrict by file glob, same dialect as `search_by_filename`: `*` any run (also `/`), `?` one character;
  no `/` matches the filename (`*.h`), with `/` the path (`fs/ext4/*.c`). String, comma list or JSON array
  (`include_files=["*.c","*.h"], exclude_files="drivers/staging/*"`); exclude wins. Case-insensitive unless `case_sensitive_files=true`.
- `sort=mtime:desc` for newest first; other fields: `size_bytes`, `line_count`, `version_num`, `path_depth`, `start_line`.
  Without `sort`, ranking applies.

## Reading the results

- Hits are **collapsed to one per file**, `limit` (default 20) counts files: right for "which files deal with X". `collapse=false`
  gives every matching chunk (several places in one big file). Collapse works inside a window of `max_chunks` (default 100, max 1000):
  if you get fewer files than `limit`, raise it. `MATCHES` is how many chunks of the file were in the window (a hint, not the total). The result line says `20 of 34 files` (exact) or `20 of >=34 files` (at least) when more files matched than `limit` shows.
- The line range and `IN` element of a collapsed hit are those of the file's best chunk.
- With `include_files` / `exclude_files`, `max_chunks` is the scan window; the footer `File filter: N of M scanned chunks matched`
  says when to raise it (up to 1000) before concluding there are no more hits.
- Read the snippet before opening anything; often it already answers the question. More: `help(topic="results")`.

## When the name is known, do not search

- `search_by_filename(name)` finds files by name (columns `UID | FILENAME | PATH`): substring (`uflash`) or glob (`Kconfig*`, `drivers/net/*.c`);
  `count=true` counts per source. It searches names and paths only, and also lists files that are in the index but not searchable
  by content, marked `[skipped: TOO_LARGE]` or `[skipped: BINARY]` (`search`/`search_regex` never see their text). Do not conclude
  that a file is absent because content search misses it: check `search_by_filename` first.
- Sibling files with similar names cause wrong answers: when two files look alike, open both before concluding.
- `search_by_element(name)` finds a class, function or method by name (definitions only, with line range; see "Structure"). For a
  name or part of it (`Sizing_field*`) use `search_by_element` with `*`, not `search`: a search for a bare identifier ranks chunks
  that mention it, not the one that defines it. Use `search` for concepts and several keywords.

## Exact text: search_regex

`search` is case-insensitive and typo tolerant, so it cannot find an exact symbol, a
case-sensitive match or a pattern. Use `search_regex(pattern)` for that:

- `search_regex("kmalloc_node", fixed=true)`: `fixed=true` matches a literal substring (no regex escaping). Without it, `pattern` is a
  Java regular expression matched per line (`search_regex("TODO\\(security\\)")`), `ignore_case=true` for case-insensitive.
- Rows are `UID | PATH | LINE | MATCH`, one per matching line (default `limit` 50); `UID` is the file UID. Follow with
  `read_file_lines(uid=<UID>, start_line=line-5, end_line=line+20)`. `count=true` gives counts per source; `ext=.c` limits and speeds up.
- A literal of 3+ bytes (`fixed=true`, or a regex containing one) is answered from a trigram index in milliseconds; a regex without
  such a literal reads every file: scope with `source` first. A new edit may be missed until the next refresh: `index=false` reads the
  disk. Details: `help(topic="exact-text")`.

## Structure: search_by_element, read_outline, read_element

For parsed code (Java, C, C++, Go, Rust, TypeScript/TSX, JavaScript, Kotlin, Python) the index knows the elements:
classes, functions, methods, fields. Use these before reading a file or guessing with search_regex.

- `search_by_element(name, kind?, source?, members?)`: where is this class, function or method defined? `name` may be simple
  (`sqlFor`), partial (`HitElements.sqlFor`) or full; `.` and `::` are equivalent; `*` is a wildcard. Output: per file a header line
  with its UID (usable as `uid=` in `read_outline`, `read_element`, `read_file_lines`), then `path:FROM-TO kind qualified.name`.
  `members=true` lists the members of a type. A name without `*` is an index lookup (milliseconds); a `*` reads every element, so
  add `source` on a large index.
- `read_outline(path, depth?, kind?, doc?)`: the elements of one file as an indented tree with line ranges. Use it instead of reading
  the whole file; `doc=true` adds the first doc line.
- `read_element(name, path?, print_line_numbers?)`: the element's source including its doc comment, numbered, in one call. If
  several elements match you get the list; repeat with `path=`. FROM-TO already includes the doc comment, so
  `read_file_lines(path, start_line=FROM, end_line=TO)` shows the same.
- Kind codes (`cls`, `mth`, `fn`, `fld`, ...) and the name formats per language: `help(topic="structure")`. Pass the simple name.
- Not every file has elements. If `search_by_element` finds nothing, fall back to `search_regex` / `search`.
- Questions about types (which methods take or return a type): `search_by_element` with a partial name or `*`, then `read_outline` or
  `read_element`.

## Reports (stored queries)

`report_list()` shows the stored reports (id, name, description, params). `report_run(report, params?)` runs one by id or name
(`params` is a JSON object string, for example `{"source":"linux"}`). `report_add(name, description, sql, params?)` stores
your own; a bad one is rejected with the reason. To write one, first read the guide
`references/reports.md` (served next to this file over MCP; otherwise `help(reports=true)`).

## Common problems and limits

Too many or no hits, only one kind of file, a cut-off hit, a stopped `search_regex`, freshness doubts: the symptom table is
`help(topic="problems")`. Limits (index lag, read-only tools, what to do when a source is not indexed): `help(topic="limits")`.
The index can lag behind the files until the operator refreshes it (`status`); the tools cannot index or change sources. `help()` lists the tools and topics of the running server; `help(skill=true)` returns this file.
