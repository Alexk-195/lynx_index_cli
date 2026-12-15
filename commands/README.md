# Command definitions (JTL): groups, format reference, generated code

Commands are declared in `commands/groups/NN_<group>.def`, one file per command group. The long
descriptions live in `commands/docs/<hotword>.txt`. `./run.sh generate` first concatenates all
`commands/groups/*.def` (sorted by file name) into `build/generated/commands.def` (gitignored),
then runs the JTL templates `commands.jtl`, `commands_registrar.jtl`, `mcp_tools.jtl` and `public_names.jtl` on it
(see `lynx_index.jtlp`; `public_names.jtl` writes `src/lynxindex/PN.java` and runs before any doc/text template);
`mcp_tools_overview.jtl` writes the checked-in LaTeX overview
`docs/mcp_tools_overview.tex` of the MCP tools (PDF: `./run.sh mcp-overview-pdf`) and `mcp_tools_overview_md.jtl` (after it, it reuses its
`OverviewUtil`) the Markdown twin `docs/mcp_tools_overview.md`: per command group the tools with public name, description and parameters, then the
CLI-only commands (`DocRegistryGeneratorTest` fails when either file is stale). Never edit the generated Java by hand outside the manual sections.

## Group files

- File name `NN_<group>.def`: the numeric prefix is the order of the group headings in `help`.
- A group file contains exactly one `group(<id>, "<Title>") { command(...) ... }` entity. The merge
  step fails on an empty folder or a file that does not start with `group(`; the generator fails on
  a `command` outside a group.
- The group id/title are emitted as `Command.getGroup()` / `getGroupTitle()`; `help` prints the
  commands under the group headings in file order, alphabetical within a group.
- To add a group: create `commands/groups/NN_<id>.def` with the next free prefix.

## Format reference

Shape of a group file (the merge step wraps all of them in `commands { ... }`):

```
group(<id>, "<Title>")
{
    command(<hotword>) { ... }
    command(<hotword>) { ... }
}
```

`<hotword>` is the bare command name (no leading '/'), the **internal name** (entity name) of the command:
the key of `commands/docs/<hotword>.txt`, the lane map, the field name in `PN` and the hidden alias (see
`public_name`). It must be a Java identifier and no Java keyword. The CLI dispatcher strips the leading '/'
from user input before lookup. The Java class name is NOT derived from the hotword (ticket 3051); it is
declared with the mandatory `class(<ClassName>)` field, and the name users SEE with the mandatory
`public_name(<name>)` field (ticket 3052, see below).

Inside a `command()` block these entities are accepted:

- `lane(read | exclusive)`: required (ticket 1971), no default: the generator fails on a command
  without it or with any other value. Selects the request-scheduler lane (#1970). Rule: a command
  that writes the SQLite DB or Meilisearch (or any other persistent state, e.g. a config file), or
  that holds the DB for a long time (eval, verify), is `exclusive`; everything else is `read`.
  Exposed as `CommandRegistry.laneOf(name)`.
- `class(<ClassName>)`: required (ticket 3051), exactly one parameter, put right after `lane(...)`. The
  Java class of the command, generated as `src/lynxindex/commands/<ClassName>.java` and used by
  `CommandRegistrar`. Rules, checked by `./run.sh generate` (the error names the command): the name is
  `[A-Z][A-Za-z0-9]*`, ends with `Command`, is not `Command` itself (the base class) and is unique across
  all groups (case-insensitive, because of case-insensitive file systems). Convention for a new command:
  PascalCase of the hotword plus `Command` (`add_note` -> `class(AddNoteCommand)`). The hotword stays the
  internal key (docs file, lane map, tests); renaming a hotword does not require renaming the class.
- `public_name(<name>)`: required (ticket 3052), exactly one parameter, put right after `class(...)`. The
  PUBLIC name: what MCP `tools/list` (tool name, signature, error texts), `help`, usage lines, TUI completion
  and the LaTeX overview show. Form `[a-z][a-z0-9_]*`. Today it equals the entity name for every command. The
  generated class passes it to `super(...)` (so `Command.getHotword()` is the public name) and overrides
  `getInternalName()` with the entity name. A rename is a pure def change: set `public_name(<new>)`, keep the
  entity name, the class and `commands/docs/<entity>.txt`. The old name keeps working: on the first rename it is the
  entity name (hidden alias; adding it to `alias(...)` is a collision), on a later rename add the previous public name to `alias(...)`.
- **Internal name = hidden alias** (ticket 3052): the entity name is always accepted on input (dispatch, `help
  <name>`, `CommandRegistry.laneOf`, `findCommand`, MCP `tools/call`, stored command lines) but is never
  listed: not in `getAliases()`, `help` (`(alias: ...)`), the `Aliases:` line, TUI completion, `tools/list`
  or the LaTeX overview. Collision rule (generator and `CommandRegistry.register`, case-insensitive, across all
  groups): public names, internal names and aliases share ONE namespace; the only allowed overlap is a
  command's internal name equal to its own public name.
- **`PN`** (ticket 3052): `src/lynxindex/PN.java`, generated by `public_names.jtl` and checked in. One
  `public static final String <entity> = "<public name>";` per command, sorted by entity name. Use
  `"Use " + PN.read_file_lines + "(uid=...)"` in Java strings (a compile-time constant, folded by javac); the
  identifier is the internal name, so neither code nor templates change when a public name changes.
  Commands without a matching def do not exist; a new command appears in `PN` after `./run.sh generate`.
- `description(<one-line description>)`: required. Short description shown in the command list.
- `alias(<name>, <name>, ...)`: optional (ticket 2040), zero or one per command. Alternative VISIBLE names
  of the command; the public name stays the canonical name. An alias must not equal any public name, internal
  name or other alias of any group (case-insensitive): the generator and `CommandRegistry.register` fail on
  a collision. Dispatch, `help <alias>`, lane lookup, auto-refresh command lines and MCP
  `tools/call` accept an alias; MCP `tools/list` keeps the canonical name only. `help` shows
  `search_by_filename (alias: <alias>)`.
- No `long_description` entity: the long description of a command is NOT declared here. It lives in
  `commands/docs/<hotword>.txt`, read at generation time: plain UTF-8 text, one line per paragraph
  (no blank lines, no markup), joined with a blank line in the extended help text. The generator
  writes the resolved text (`{{entity}}` replaced by public names) to the classpath resource
  `src/resources/command_help/<hotword>.txt` (generated, checked in, never hand-edited; the generator also
  deletes the file of a command that has no docs file any more); the generated class holds no help string.
  `Command.getExtendedHelp()` in the base class loads it by `getInternalName()` (`CommandHelpResources`: classpath
  `command_help/<entity>.txt`, UTF-8, cached, absent or empty = null; a hand-written override still wins).
  `run.sh build`, `test` and `package` copy `src/resources/<folder>/` next to the classes and into the jar, so the
  help is found from any CWD (ticket 3160). No file = no long description. A `long_description` entity, an empty line in a .txt, or a .txt without a
  matching command fails the generation.
- **Names in texts (ticket 3057):** every def string value and every `commands/docs` text names a command as
  `{{entity}}` (internal entity name). It is resolved to the public name when the defs are read
  (`TemplateUtil.allCommands` for def strings, `resolveNames` in `commands.jtl` for the doc text), so a rename
  via `public_name(...)` needs no text edit. An unknown entity or a stray `{{`/`}}` fails the generation.
  `./run.sh generate` also removes the stale template classes first and fails on `Compilation failed`.
- **Markdown docs (ticket 3058):** `commands/text_docs.jtl` (last entry of `lynx_index.jtlp`) renders every template `docs/src/<path>.md.tmpl` (a `.tmpl` suffix is mandatory; a template starts with a `// @file_purpose` comment header that is not part of the output) to the same
  path without the suffix (README.md, DESIGN.md, `skills/lynx-search/SKILL.md`, `docs/reports.md`, `docs/mcp_tools.md`), resolving `{{entity}}`. Edit `docs/src/<path>.md.tmpl`,
  then `./run.sh generate`; a hand edit of an output fails the generation and `DocRegistryConsistencyTest.textDocs_areUpToDateWithTheirSources`.
  The SKILL.md `version:` line comes from `LynxIndexCLI.VERSION`.
- `first_argument(<name>, <type>, <required>, <default>, <description>)`: optional. Declares the
  single positional argument that comes before any --flags on the CLI. At most one per command, and
  if present it must be declared BEFORE any `param` entry. Omit when the command takes none.
- `param(<name>, <type>, <required>, <default>, <description>)`: optional. Declares one --flag.
  Multiple allowed, all after the `first_argument` entry (if any).
- Others (see the existing groups): `keywords(...)`, `mcp_tool(true|false)`,
  `mcp_description(...)`, `mcp_sibling(...)`, `mcp_array_params(...)`, `debug()`.

`first_argument` and `param` share the same fixed 5-slot signature:

- `<name>`: identifier; for params the template emits "--<name>" in usage text and on the CLI
  (do NOT include a leading `--`).
- `<type>`: one of `string | integer | boolean | path` (mapped to StringArg / IntegerArg /
  BooleanArg / PathArg via toPascal(type) + "Arg").
- `<required>`: `true | false`.
- `<default>`: default value as string; use "" for none (the Arg field is then null when the user
  doesn't supply a value).
- `<description>`: human-readable description for help text.

Quoting rules:

- Bare tokens (letters, digits, underscores only) may be unquoted: `true`, `false`, `all`, `50`.
- Anything containing spaces, commas, quotes, punctuation, or any other non-identifier character
  MUST be enclosed in double quotes: `"Print in uppercase"`, `"Node type filter or 'all'"`.
- All JTL params are strings internally; the template interprets them according to their slot.
