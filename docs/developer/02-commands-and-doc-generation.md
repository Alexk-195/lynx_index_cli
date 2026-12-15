# Developer manual, chapter 02: commands and doc generation

**What you learn here:** how to add a CLI command (def file, long description, manual sections, registration), how commands are named and renamed
(public name, hidden alias), and how the generated Markdown docs work (templates, placeholders, the hand-edit guard).
The def format itself (every field, the generated files) is documented in [commands/README.md](../../commands/README.md); this chapter is the workflow.

## Adding CLI commands

Commands are declared in `commands/groups/NN_<group>.def` (one file per command group; format
reference in `commands/README.md`) and generated via the JTL template in `commands/commands.jtl`.
`./run.sh generate` first concatenates all group files (sorted by file name) into
`build/generated/commands.def`, which the three command templates read. The generated Java stubs live in
`src/lynxindex/commands/<Name>Command.java`.

### 1. Add a `command(...)` block to the group file in `commands/groups/`

Every command lives inside the `group(<id>, "<Title>") { ... }` entity of exactly one group file
(`10_search`, `20_read`, `30_sources`, `40_index`, `50_auto_refresh`, `60_report`, `70_system`);
the generator fails on a command outside a group. To add a group, create `commands/groups/NN_<id>.def`
with the next free numeric prefix (it sets the group order in help). The command list is shown
under the group headings, alphabetical within a group.

```
command(<hotword>)
{
    lane(read)
    class(<Name>Command)
    public_name(<name>)
    description("Short one-line summary.")
    first_argument(<name>, <type>, <required>, <default>, <description>)
    param(<name>, <type>, <required>, <default>, <description>)
}
```

- Optional long description: create `commands/docs/<hotword>.txt` (plain UTF-8, **one line per paragraph**, no blank lines, no markup, quotes unescaped). The generator reads it at generation time, joins the lines with a blank line and writes the resolved text (public names) to the generated classpath resource `src/resources/command_help/<hotword>.txt`, which `Command.getExtendedHelp()` loads by the internal name (ticket 3160; the class holds no help string, never edit the resource by hand). No file = no long description. Do not add a `long_description` entity to the def; that, an empty line in the file, or a `.txt` without a matching command fails `./run.sh generate`.
- `first_argument` — the positional text argument (at most one, declared before any `param`). Omit if the command takes no positional argument.
- `param` — a `--flag value` argument. Omit entirely if the command has no flags.
- Supported types: `string`, `integer`, `boolean`, `path`.
- An empty default (`""`) means the field is `null` when the user doesn't supply it.
- **No leading `--`** on param names — the template adds it.
- For `boolean` params, always declare an explicit default (`false`) and require callers to pass `--flag true` / `--flag false` (bare flags without a value are a parse error).

`lane(read|exclusive)`, `class(<Name>Command)` and `public_name(<name>)` are mandatory (the class name is no longer derived from the
hotword, ticket 3051: PascalCase of the hotword plus `Command`, unique, valid identifier; `public_name` is the name users see,
ticket 3052, initially equal to the `command(<name>)` entity name; `./run.sh generate`
fails with a message naming the command otherwise). The entity name stays the INTERNAL key forever (docs file, lane map, tests, `PN` field)
and keeps working as a hidden alias; `src/lynxindex/PN.java` (generated, checked in) has one constant per command, value = public name:
write `PN.<entity>` instead of a literal public name in new Java strings (`"Next: " + PN.<entity> + "(uid)"`; javac folds it, ticket 3059).
`CommandNameLiteralTest` fails on a string literal under `src/lynxindex` that names a command (same rules as `scripts/name_refs.py java`; comments and the generated parts are skipped);
a key that no user reads goes into its `ALLOWED` map with a reason. Since ticket 3055 the scan also flags a name in quotes (`'<name> --source'`), with a flag (`<name> --source`), after `Next:`/`with`/`try`, before or after an arrow and in an `X or Y` pair of names.
`InternalNameLeakTest` (ticket 3055) renames EVERY public name in a temp project (`zz_<entity>`), regenerates docs, tool descriptions and command texts and fails when a generated text still names an entity by its internal name (same forms; a line that keeps a name for a parameter, sub-command or column goes into its `DOC_ALLOWED` list with a reason); the same scan runs on the real outputs for every entity whose public name differs, and on registry output with hand-registered test commands. Optional `alias(<name>, ...)` inside `command(...)` gives the command alternative names (see
"Rename a command via alias" below). `description(...)` is the one-line text of help.

**Naming a command in a def string, a `commands/docs` text or a doc template (ticket 3057):** write the internal entity name between two opening and two closing curly braces
(a placeholder, for example around `<entity>`), never the literal name. `./run.sh generate` replaces it by the PUBLIC name; an unknown entity or a stray
pair of double braces fails the generation (message names the command or doc file; no escape, the braces are reserved, so this very text cannot show a placeholder literally). Ordinary words
(search, count, status) and parameter values (`count=true`) stay literal.
`python3 scripts/name_refs.py scan --verbose <files>` lists the names it finds in a text and `apply ... --out <dir>` proposes the placeholders.

### 2. Regenerate

```
./run.sh generate
```

A new `src/lynxindex/commands/<Name>Command.java` is produced with typed
`Arg<T>` fields, a constructor, and an empty `executeImpl(cli)` containing a
manual section (`//--jtl--execute--begin--*` / `//--jtl--execute--end--*`).

### 3. Implement logic in the manual sections

Only write code between the manual-section markers — everything outside is
overwritten on the next regeneration.

| Manual section | Purpose |
|----------------|---------|
| `imports`      | Extra `import` statements needed by your logic |
| `execute`      | Body of `executeImpl(cli)` |
| `helpers`      | Private helper methods or fields used only by `executeImpl` |

Read argument values via `.get()` on the generated `Arg<T>` fields. Guard
against `null` for any arg whose default slot is empty (`""`).

```java
//--jtl--execute--begin--*
    String text = this.text.get();         // required — never null
    Integer sourceId = this.id.get();      // optional — null when not supplied
    // ... use Database.getConnection(), report via cli.getConsole()
//--jtl--execute--end--*
```

### 4. Register the command

Command registration is now done automatically driven by code generation using JTL from template "command_registrar.jtl" which generated CommandRegistrar.java. Adding the command to its group file is sufficient.

### 5. Build and smoke-test

```
./run.sh build
./run.sh test-one <TestClassName>
./run.sh run <hotword> "<args>"
```

For writing tests follow the conventions of the existing tests in `src/test/` (JUnit 5, in-memory SQLite, one test class per production class).

## Naming rules for commands (ticket 3050, 10.4.0)

One word first: the area. `search_*` look-ups (search_count, search_regex, search_by_filename, search_by_element,
search_recent; search is the base), `read_*` reading (read_file_lines, read_element,
read_outline, ...), `source_*` the managed sources (singular), `index_*` index administration, `report_*` reports,
`auto_refresh_*` the schedule; system commands stay bare (status, version, help, eval, db_query, refresh,
refresh_all, list_folder). Same verb for the same meaning (`remove`, not `delete`; `set` for changing options). A new
command follows this scheme; see `RenameAliasTest` for the table of the old names.

## Rename a command via alias

Since 10.4.0 (ticket 3056) 21 commands have a public name that differs from their entity name (the entity name of
`command(...)` in `commands/groups/*.def` is the old name; `RenameAliasTest` has the table). To give a command a better
name without renaming its class (the explicit `class(...)` field, ticket 3051), file, tests or history, change its
`public_name(...)` (ticket 3052; never change the entity name or `class(...)`). Real example: the command now called search_by_filename was renamed this way. Its def keeps the old entity name in `command(<entity>)`
and the class `FindFilesCommand`, and changes only the `public_name(...)` line (the name users see):

```
command(<entity>)
{
    class(<Name>Command)
    public_name(<new name>)
    ...
}
```

- The entity name stays the internal key forever: the class, `CommandRegistry.laneOf`,
  docs file `commands/docs/<entity>.txt`, `PN.<entity>` (its value is the public name), tests. It is a
  HIDDEN alias: accepted on input everywhere (CLI, prompt, MCP `tools/call`) for good, but never listed (help,
  completion, help cards, `tools/list`, LaTeX overview). A call by it runs and ends with one line
  `Note: <entity> is now <public name> (the old name still works).` (`CommandRegistry.renameHint`; CLI dispatch,
  `help <old>` and MCP). The owner decided (3050) that these old names are never removed. The public name is the
  canonical name in help and the MCP `tools/list` entry. Do NOT add the entity name to `alias(...)`: that is a
  collision and fails generation.
- On a later rename (public name A -> public name B), add the previous public name to `alias(...)` if it should keep
  working; the entity name still needs no alias.
- Tests that assert visible output keep LITERAL public names (a rename shows as a test change); tests that only
  dispatch may keep the entity name (hidden alias). `RenameAliasTest` holds the old -> new table.
- An alias is accepted on input everywhere a command name is looked up: prompt, `help <alias>`,
  stored `auto_refresh_*` command lines, MCP `tools/call` (it is not listed in `tools/list`), TUI
  completion and help card. help shows `<public name> (alias: x)` for a declared alias.
- An alias must not equal any public name, internal name or other alias (case-insensitive, across all groups; the own internal name may equal the own public name);
  `./run.sh generate` and `CommandRegistry.register` fail on a collision. It is optional: there is no
  check for a missing alias.
- Do not rename the class, file or tests: the public name is a def change only.

## Generated Markdown docs and templates

**Generated Markdown docs (ticket 3058):** `README.md`, `DESIGN.md`, `skills/lynx-search/SKILL.md`, `docs/reports.md`, `docs/help_topics.md`, `docs/mcp_tools.md`, the user manual `docs/manual/*.md` and the developer manual `docs/developer/*.md`
are OUTPUTS (`docs/mcp_tools.md` explains the concepts only; the tool list is the separate generated `docs/mcp_tools_overview.md`, see `commands/README.md`). Their sources are the templates `docs/src/<same relative path>.tmpl` (e.g. `docs/src/skills/lynx-search/SKILL.md.tmpl`; the suffix keeps a template from being mistaken for its output); edit the template, name commands
as a placeholder (entity name in double curly braces, see above), run `./run.sh generate` and commit source and output together. `commands/text_docs.jtl` renders every non-dot file under
`docs/src/` (it must be named `<target>.md.tmpl`; templates start with a `// @file_purpose` comment header (optionally `// @keywords`) that is not part of the output: the generator strips the leading `// @` lines only, `//` lines in the body stay; a new doc is a new template there, no generator change); a source must be non-empty, end with a newline and have no CR. Guards:
`./run.sh generate` fails when an output was edited by hand (hash list `docs/src/.generated.sha256`, git-ignored; message "Move the change into
docs/src/<path>.tmpl ...; to discard it, delete <path> first") and `DocRegistryConsistencyTest.textDocs_areUpToDateWithTheirSources` fails when an
output differs from its source. Release step: the `version:` line of SKILL.md is stamped from `LynxIndexCLI.VERSION` by the template (and again by
`run.sh package`), so bump only `LynxIndexCLI.VERSION`; keep the source's line equal for readability. Other `.md` files (CONTRIBUTING, `docs/*.md`
analysis docs, tickets) are plain hand-written files.

A new chapter or manual page is a new template `docs/src/docs/<manual|developer>/<name>.md.tmpl` plus its generated output, committed together; the
index page of the manual (`docs/src/docs/manual/README.md.tmpl`, `docs/src/docs/developer/README.md.tmpl`) links it.

## Next

- [Chapter 03](03-build-test-release.md), build, test, release.
- Def file format, fields and generated files: [commands/README.md](../../commands/README.md).
- Back to the [developer manual index](README.md).
