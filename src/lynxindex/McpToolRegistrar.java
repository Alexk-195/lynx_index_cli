// @file_purpose Generated MCP tool registry: JSON schemas + dispatch for all mcp_tool(true) commands.
// @keywords inputSchema buildTools extractPositional extractFlags properties dispatch MCP
// Generated from commands/groups/*.def and commands/mcp_tools.jtl.
// Do not edit manually — regenerate with: ./run.sh generate
package lynxindex;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.LinkedHashMap;
import java.util.Map;

import static lynxindex.McpToolSupport.*;

/**
 * Generated MCP tool registry. The tool list, JSON input schemas, and dispatch switch are
 * derived from {@code commands/groups/*.def} — never edit this file directly.
 * Regenerate with {@code ./run.sh generate}.
 */
public class McpToolRegistrar {

    private McpToolRegistrar() {}

    // =========================================================================
    // Tool list
    // =========================================================================

    static ArrayNode buildTools(ObjectMapper mapper) {
        ArrayNode tools = mapper.createArrayNode();
        // -- search --
        {
            ObjectNode props = mapper.createObjectNode();
            props.setAll(p(mapper, "query", "string", "Full-text search query (typo tolerance on)"));
            props.setAll(pSource(mapper, "source", "Filter by source/project name — single string \"linux\", comma-separated \"linux,myrepo\", or JSON array [\"linux\",\"myrepo\"]"));
            props.setAll(p(mapper, "type", "string", "Filter by content type: code|docs|book|example (omit = all types)"));
            props.setAll(p(mapper, "ext", "string", "Filter by file extension (e.g. .c or .py)"));
            props.setAll(p(mapper, "date_after", "string", "Filter: modified on or after this date (ISO 8601 e.g. 2024-01-01 or Unix epoch seconds)"));
            props.setAll(p(mapper, "date_before", "string", "Filter: modified on or before this date (ISO 8601 or Unix epoch seconds)"));
            props.setAll(p(mapper, "sort", "string", "Sort field:asc or field:desc; valid fields: mtime, size_bytes, line_count, version_num, path_depth, start_line (e.g. sort=mtime:desc)"));
            props.setAll(p(mapper, "limit", "integer", "Maximum number of final results: files if collapse=true, chunks if collapse=false (default 20)"));
            props.setAll(p(mapper, "max_chunks", "integer", "Chunks fetched from the index before collapsing to files (default 100, max 1000, must be >= limit); ignored when collapse=false. matched_chunks counts chunks within this window"));
            props.setAll(p(mapper, "collapse", "boolean", "Collapse results to one (top-ranked) hit per file (default true; pass false for every matching chunk)"));
            props.setAll(pSource(mapper, "include_files", "Keep only files whose name matches at least one of these globs — string, comma-separated or JSON array; * = any run of characters (also /), ? = one character, no / = filename, with / = whole path (leading directories may be omitted); case-insensitive; combines with the other filters by AND"));
            props.setAll(pSource(mapper, "exclude_files", "Drop files whose name matches any of these globs (same dialect and input forms as include_files); exclude wins over include"));
            props.setAll(p(mapper, "case_sensitive_files", "boolean", "Match include_files/exclude_files case-sensitively (default false); content matching stays case-insensitive — use search_regex for case-sensitive content search"));
            props.setAll(p(mapper, "facets", "boolean", "Add a line with the matching chunks per source and ext over ALL matches, not only the listed ones (default true; false = no line); act on it with source= or ext=; also the counts without the filters on a weak scoped result (under 3 files)"));
            tools.add(tool(mapper, "search", "search(query, source?, type?, ext?, date_after?, date_before?, sort?, limit?, max_chunks?, collapse?, include_files?, exclude_files?, case_sensitive_files?, facets?) Keyword search (case-insensitive; case-sensitive content is search_regex). Hits: UID (chunk), FILE_UID, IN (element). Next: read_file_lines(uid).",
                schema(mapper, mapper.createArrayNode().add("query"), props)));
        }
        // -- search_by_filename --
        {
            ObjectNode props = mapper.createObjectNode();
            props.setAll(p(mapper, "name", "string", "Filename substring, or glob with * (any run of characters) and ? (one character), case-insensitive; a glob matches the whole filename (whole path if it contains '/')"));
            props.setAll(pSource(mapper, "source", "Limit results to this source/project — single string \"linux\", comma-separated \"linux,myrepo\", or JSON array [\"linux\",\"myrepo\"]; unknown names are an error"));
            props.setAll(p(mapper, "limit", "integer", "Maximum number of results (default 20, 1 to 1000); ignored with count"));
            props.setAll(p(mapper, "count", "boolean", "Return only the number of matching files per source plus a total (no paths); limit is ignored"));
            props.setAll(p(mapper, "detailed", "boolean", "Add columns SIZE (stored bytes) and HASH (stored CRC32, 8 hex digits; - for a skipped file); ignored with count"));
            tools.add(tool(mapper, "search_by_filename", "search_by_filename(name, source?, limit?, count?, detailed?) Find files; substring or */? glob (Kconfig*, ??.h). Returns UID, FILENAME, PATH; count=true: counts per source. Next: read_file_lines(uid).",
                schema(mapper, mapper.createArrayNode().add("name"), props)));
        }
        // -- search_by_element --
        {
            ObjectNode props = mapper.createObjectNode();
            props.setAll(p(mapper, "name", "string", "Simple name (sqlFor), partially qualified (HitElements.sqlFor) or qualified name; . and :: are equivalent; case-sensitive; * is a wildcard; a name with parentheses (sqlFor(int)) matches that exact signature, otherwise all overloads match"));
            props.setAll(p(mapper, "kind", "string", "Element kinds: codes (mth,fn) or the words type (cls ifc st enm), callable (mth fn ctor), field (fld prp ev); default every kind except ns (namespace only with kind=ns)"));
            props.setAll(pSource(mapper, "source", "Filter by source/project name — single string \"linux\", comma-separated \"linux,myrepo\", or JSON array [\"linux\",\"myrepo\"]; unknown names are an error"));
            props.setAll(p(mapper, "members", "boolean", "Under each type-like match (class, interface, struct, enum, namespace) list its members one level deep, also Go and Rust methods defined in other files (cap 100 per match)"));
            props.setAll(p(mapper, "limit", "integer", "Maximum number of matches (default 20, max 200)"));
            tools.add(tool(mapper, "search_by_element", "search_by_element(name, kind?, source?, members?, limit?) Find a class, function, method or field by simple, partial or qualified name (Foo, Foo.bar, a.Foo.bar(int); * wildcard). Prints path:FROM-TO kind name; members=true adds a type's members.",
                schema(mapper, mapper.createArrayNode().add("name"), props)));
        }
        // -- search_regex --
        {
            ObjectNode props = mapper.createObjectNode();
            props.setAll(p(mapper, "pattern", "string", "Regular expression (or literal substring with --fixed, which may contain newlines) to match against each line"));
            props.setAll(pSource(mapper, "source", "Limit to this source/project — single \"linux\", comma-separated \"linux,myrepo\", or JSON array"));
            props.setAll(p(mapper, "fixed", "boolean", "Treat pattern as a literal substring instead of a regex (may span lines unless --ignore_case)"));
            props.setAll(p(mapper, "ignore_case", "boolean", "Case-insensitive matching"));
            props.setAll(p(mapper, "limit", "integer", "Maximum number of matching lines to return (default 50)"));
            props.setAll(p(mapper, "ext", "string", "Filter by file extension (e.g. .c or .py)"));
            props.setAll(p(mapper, "non_utf8", "boolean", "Also search files that are not valid UTF-8 (default false: skipped and counted)"));
            props.setAll(p(mapper, "count", "boolean", "Only print per-source and total matching-line counts, no lines (ignores --limit)"));
            props.setAll(p(mapper, "index", "boolean", "Use the trigram index to pick candidate files (default true); false scans every file on disk, which also finds text in files changed since the last refresh"));
            props.setAll(p(mapper, "profile", "boolean", "Print the profiling block after the results (default false)"));
            tools.add(tool(mapper, "search_regex", "search_regex(pattern, source?, fixed?, ignore_case?, limit?, ext?, non_utf8?, count?, index?, profile?) Exact/regex text search, like grep (fixed=true for literals); index-fast for 3+ byte literals, reflects last refresh (index=false scans disk). Rows UID (file), PATH, LINE, MATCH. Next: read_file_lines(uid).",
                schema(mapper, mapper.createArrayNode().add("pattern"), props)));
        }
        // -- search_recent --
        {
            ObjectNode props = mapper.createObjectNode();
            props.setAll(pSource(mapper, "source", "Limit to this source/project — single \"linux\", comma-separated \"linux,myrepo\", or JSON array"));
            props.setAll(p(mapper, "limit", "integer", "Maximum number of files to return (default 20)"));
            tools.add(tool(mapper, "search_recent", "search_recent(source?, limit?) List recently modified files (UID, MODIFIED, SIZE, PATH), newest first. Next: read_file_lines(uid).",
                schema(mapper, null, props)));
        }
        // -- search_count --
        {
            ObjectNode props = mapper.createObjectNode();
            props.setAll(p(mapper, "query", "string", "Full-text search query to count matches for"));
            props.setAll(pSource(mapper, "source", "Filter by source/project — single, comma-separated, or JSON array"));
            props.setAll(p(mapper, "type", "string", "Filter by content type: code|docs|book|example"));
            props.setAll(p(mapper, "ext", "string", "Filter by file extension (e.g. .c or .py)"));
            tools.add(tool(mapper, "search_count", "search_count(query, source?, type?, ext?) Count matches per source/type/extension, no snippets. Use before search when unsure which source holds a term. Next: search.",
                schema(mapper, mapper.createArrayNode().add("query"), props)));
        }
        // -- read_file_lines --
        {
            ObjectNode props = mapper.createObjectNode();
            props.setAll(p(mapper, "path", "string", "Project-prefixed file path (e.g. linux/fs/open.c); a prefixed UID (F-..., C-...) given here is used as uid. Give path or uid, not both"));
            props.setAll(p(mapper, "uid", "string", "File or folder UID (F-...) or chunk UID (C-..., from search); the prefix is required, a plain number is rejected. Give path or uid, not both"));
            props.setAll(p(mapper, "start_line", "integer", "First line (1-based, inclusive, >= 1); without end_line: 21 lines from here"));
            props.setAll(p(mapper, "end_line", "integer", "Last line (1-based, inclusive, >= start_line, clamped to the file length); without start_line: the 21 lines ending here"));
            props.setAll(p(mapper, "max_lines", "integer", "Maximum number of lines printed on every route (default 500; 0 = no limit)"));
            props.setAll(p(mapper, "context_lines", "integer", "Lines added above and below the chunk or the explicit range (default 10 around a chunk without range, else 0; ignored for the whole file)"));
            props.setAll(p(mapper, "print_line_numbers", "boolean", "Prefix every line with its 1-based line number, e.g. '120: text' (default true; pass false for raw text)"));
            tools.add(tool(mapper, "read_file_lines", "read_file_lines(path?, uid?, start_line?, end_line?, max_lines?, context_lines?, print_line_numbers?) Read by path or UID: C- = search hit plus context_lines; F-/path = whole file up to max_lines, or start_line/end_line (start_line alone: 21 lines).",
                schema(mapper, null, props)));
        }
        // -- read_outline --
        {
            ObjectNode props = mapper.createObjectNode();
            props.setAll(p(mapper, "path", "string", "Project-prefixed node path (e.g. lynx/lynxindex/HitElements.java) — use paths from search or search_by_filename; give path or uid"));
            props.setAll(p(mapper, "uid", "string", "Alternative to path: file UID (F-..., as printed by search_by_filename, list_folder or read_file_lines) or a plain file number; a chunk UID (C-...) from search reads its file and says so in a Hint line first. Give path or uid"));
            props.setAll(p(mapper, "depth", "integer", "Maximum depth shown (0 = only the top level; default: all levels)"));
            props.setAll(p(mapper, "kind", "string", "Only these kinds: codes (mth,fn) or the words type (cls ifc st enm), callable (mth fn ctor), field (fld prp ev); a hidden parent is replaced by its children"));
            props.setAll(p(mapper, "doc", "boolean", "Append the first line of each element's doc comment (at most 80 characters)"));
            props.setAll(p(mapper, "limit", "integer", "Maximum number of lines (default 300, max 1000)"));
            tools.add(tool(mapper, "read_outline", "read_outline(path?, uid?, depth?, kind?, doc?, limit?) Structure of one file by PATH or UID as an indented tree: kind name START-END per class, method, field. Cheaper than reading the file; then read_file_lines. Options: depth, kind, doc, limit.",
                schema(mapper, null, props)));
        }
        // -- read_element --
        {
            ObjectNode props = mapper.createObjectNode();
            props.setAll(p(mapper, "name", "string", "Simple name (sqlFor), partially qualified (HitElements.sqlFor) or qualified name; . and :: are equivalent; case-sensitive; * is a wildcard; a name with parentheses (sqlFor(int)) matches that exact signature, otherwise all overloads match"));
            props.setAll(p(mapper, "path", "string", "Only elements of this exact project-prefixed file path (e.g. lynx/lynxindex/HitElements.java); use it when several elements match"));
            props.setAll(p(mapper, "uid", "string", "Alternative to path: restrict to the file with this UID (F-...) or plain file number; a chunk UID (C-...) uses the chunk's file and says so in a Hint line first; a folder is an error"));
            props.setAll(p(mapper, "kind", "string", "Element kinds: codes (mth,fn) or the words type (cls ifc st enm), callable (mth fn ctor), field (fld prp ev); default every kind except ns (namespace only with kind=ns)"));
            props.setAll(p(mapper, "source", "string", "Filter by source/project name — single string \"linux\", comma-separated \"linux,myrepo\", or JSON array [\"linux\",\"myrepo\"]; unknown names are an error"));
            props.setAll(p(mapper, "max_lines", "integer", "Maximum number of lines (default 150, max 1000); a longer element is cut with a footer"));
            props.setAll(p(mapper, "print_line_numbers", "boolean", "Prefix every line with its 1-based line number (default true); false prints the raw lines"));
            tools.add(tool(mapper, "read_element", "read_element(name, path?, uid?, kind?, source?, max_lines?, print_line_numbers?) Read one class, function or method by NAME with its doc comment and line numbers, in one call. Several matches: candidates are listed; pass path.",
                schema(mapper, mapper.createArrayNode().add("name"), props)));
        }
        // -- list_folder --
        {
            ObjectNode props = mapper.createObjectNode();
            props.setAll(p(mapper, "path", "string", "Project-prefixed path to explore (e.g. linux or linux/fs); omit to start at source root"));
            props.setAll(p(mapper, "source", "string", "Project/source name (single string only); required when no path and no uid is given"));
            props.setAll(p(mapper, "uid", "string", "Alternative to path: UID (F-...) of a folder or file, or a plain number; a chunk UID (C-...) uses the chunk's file and says so in a Hint line first"));
            props.setAll(p(mapper, "depth", "integer", "Depth of subtree to show (default 1)"));
            tools.add(tool(mapper, "list_folder", "list_folder(path?, source?, uid?, depth?) List folders and files under PATH or a source root. Next: read_file_lines.",
                schema(mapper, null, props)));
        }
        // -- source_list --
        {
            ObjectNode props = mapper.createObjectNode();
            props.setAll(p(mapper, "detailed", "boolean", "Also show path, revision, recursive flag, size limit and .h language for each source"));
            tools.add(tool(mapper, "source_list", "source_list(detailed?) List indexed sources; pass a name as source to search.",
                schema(mapper, null, props)));
        }
        // -- report_add --
        {
            ObjectNode props = mapper.createObjectNode();
            props.setAll(p(mapper, "name", "string", "Report name: [a-z][a-z0-9_-]*, at most 64 characters, unique"));
            props.setAll(p(mapper, "description", "string", "What the report answers (at most 300 characters)"));
            props.setAll(p(mapper, "sql", "string", "One SELECT or WITH ... SELECT that reads only v_files and v_elements; values as :name parameters"));
            props.setAll(p(mapper, "params", "string", "Declared parameters, comma separated: name or name:int or name:real (default type text); each must be used as :name in the SQL"));
            tools.add(tool(mapper, "report_add", "report_add(name, description, sql, params?) Store a named report: one SELECT over the views v_files and v_elements only (columns: help(reports=true)). Rejected at once with a reason. Values as :name parameters declared in params (name or name:int).",
                schema(mapper, mapper.createArrayNode().add("name").add("description").add("sql"), props)));
        }
        // -- report_list --
        {
            ObjectNode props = mapper.createObjectNode();
            props.setAll(p(mapper, "sql", "boolean", "Also print the SQL of every report"));
            tools.add(tool(mapper, "report_list", "report_list(sql?) List stored reports: id, name, description, declared params (sql=true also shows the SQL). Run one with report_run(id).",
                schema(mapper, null, props)));
        }
        // -- report_run --
        {
            ObjectNode props = mapper.createObjectNode();
            props.setAll(p(mapper, "report", "string", "Report id (number) or unique name"));
            props.setAll(p(mapper, "params", "string", "JSON object (or name=value,name2=value2 on the CLI) with a value for every declared parameter, e.g. {\"source\":\"linux\",\"min_size\":1000}"));
            props.setAll(p(mapper, "limit", "integer", "Maximum rows returned (default 200, hard cap 1000)"));
            tools.add(tool(mapper, "report_run", "report_run(report, params?, limit?) Run a stored report by id (or unique name): a text table, 200 rows default, max 1000, 5 s timeout. params: JSON object with a value for every declared parameter, e.g. {\"source\":\"linux\"}.",
                schema(mapper, mapper.createArrayNode().add("report"), props)));
        }
        // -- report_remove --
        {
            ObjectNode props = mapper.createObjectNode();
            props.setAll(p(mapper, "report", "string", "Report id (number) or unique name"));
            tools.add(tool(mapper, "report_remove", "report_remove(report) Delete a stored report by id (or unique name), e.g. to replace a faulty one with report_add.",
                schema(mapper, mapper.createArrayNode().add("report"), props)));
        }
        // -- version --
        {
            ObjectNode props = mapper.createObjectNode();
            tools.add(tool(mapper, "version", "version() Print the application version.",
                schema(mapper, null, props)));
        }
        // -- help --
        {
            ObjectNode props = mapper.createObjectNode();
            props.setAll(p(mapper, "skill", "boolean", "Return the full lynx-search agent skill (SKILL.md, verbatim, YAML front matter included) instead of the quick reference"));
            props.setAll(p(mapper, "reports", "boolean", "Return the guide for writing reports (docs/reports.md, verbatim): views and columns, parameters, limits, what is rejected, examples, performance tips"));
            props.setAll(p(mapper, "topic", "string", "Return one help topic (the details the lynx-search skill leaves out): problems, limits, exact-text, structure, results, uids, migration; an unknown name lists the topics"));
            tools.add(tool(mapper, "help", "help(skill?, reports?, topic?) Quick reference: tools, path format, workflow, source rules. skill=true: the full lynx-search skill (SKILL.md). reports=true: guide for writing reports. topic=<name>: a detail topic (problems, limits, results, ...).",
                schema(mapper, null, props)));
        }
        // -- status --
        {
            ObjectNode props = mapper.createObjectNode();
            props.setAll(p(mapper, "source", "string", "Scope the source list and sync comparison to one or a CSV subset of sources (omit = all)"));
            props.setAll(p(mapper, "details", "boolean", "Also show SQLite version, source paths, node types and index states"));
            props.setAll(p(mapper, "tables", "boolean", "Also list every application table with its row count (capped, fast)"));
            props.setAll(p(mapper, "exact", "boolean", "With --tables: exact COUNT(*) per table instead of capped counts (slow on huge DBs)"));
            props.setAll(p(mapper, "json", "boolean", "Print the facts as one JSON object instead of text (version, database, checks, config, sync, elements, auto-refresh; same exit code)"));
            tools.add(tool(mapper, "status", "status(source?, details?, tables?, exact?, json?) Health check: environment, database, sources, Meilisearch sync.",
                schema(mapper, null, props)));
        }
        return tools;
    }

    // =========================================================================
    // Tool -> command mapping
    // =========================================================================

    /**
     * The INTERNAL command name (the entity name, the key of the lane map) an MCP tool dispatches to, or
     * {@code null} for an unknown tool. The tool may be given by its public name, its internal name or an
     * alias. Use with {@link CommandRegistry#laneOf(String)}.
     */
    public static String commandOf(String tool) {
        if (tool == null) return null;
        return switch (tool) {
            case "search" -> "search";
            case "search_by_filename", "find_files" -> "find_files";
            case "search_by_element", "find_element" -> "find_element";
            case "search_regex", "grep" -> "grep";
            case "search_recent", "recent" -> "recent";
            case "search_count", "count" -> "count";
            case "read_file_lines" -> "read_file_lines";
            case "read_outline", "outline" -> "outline";
            case "read_element" -> "read_element";
            case "list_folder" -> "list_folder";
            case "source_list", "list_sources" -> "list_sources";
            case "report_add" -> "report_add";
            case "report_list" -> "report_list";
            case "report_run" -> "report_run";
            case "report_remove", "report_delete" -> "report_delete";
            case "version" -> "version";
            case "help" -> "help";
            case "status" -> "status";
            default -> null;
        };
    }

    // =========================================================================
    // Positional extraction
    // =========================================================================

    public static String extractPositional(String tool, JsonNode params) {
        return switch (tool) {
            case "search" -> {
                JsonNode n = params.path("query");
                if (n.isMissingNode() || n.isNull())
                    throw new IllegalArgumentException(needs("search"));
                yield n.asText();
            }
            case "search_by_filename", "find_files" -> {
                JsonNode n = params.path("name");
                if (n.isMissingNode() || n.isNull())
                    throw new IllegalArgumentException(needs("search_by_filename"));
                yield n.asText();
            }
            case "search_by_element", "find_element" -> {
                JsonNode n = params.path("name");
                if (n.isMissingNode() || n.isNull())
                    throw new IllegalArgumentException(needs("search_by_element"));
                yield n.asText();
            }
            case "search_regex", "grep" -> {
                JsonNode n = params.path("pattern");
                if (n.isMissingNode() || n.isNull())
                    throw new IllegalArgumentException(needs("search_regex"));
                yield n.asText();
            }
            case "search_recent", "recent" -> null;
            case "search_count", "count" -> {
                JsonNode n = params.path("query");
                if (n.isMissingNode() || n.isNull())
                    throw new IllegalArgumentException(needs("search_count"));
                yield n.asText();
            }
            case "read_file_lines" -> {
                JsonNode n = params.path("path");
                yield (n.isMissingNode() || n.isNull()) ? null : n.asText();
            }
            case "read_outline", "outline" -> {
                JsonNode n = params.path("path");
                yield (n.isMissingNode() || n.isNull()) ? null : n.asText();
            }
            case "read_element" -> {
                JsonNode n = params.path("name");
                if (n.isMissingNode() || n.isNull())
                    throw new IllegalArgumentException(needs("read_element"));
                yield n.asText();
            }
            case "list_folder" -> {
                JsonNode n = params.path("path");
                yield (n.isMissingNode() || n.isNull()) ? null : n.asText();
            }
            case "source_list", "list_sources" -> null;
            case "report_add" -> {
                JsonNode n = params.path("name");
                if (n.isMissingNode() || n.isNull())
                    throw new IllegalArgumentException(needs("report_add"));
                yield n.asText();
            }
            case "report_list" -> null;
            case "report_run" -> {
                JsonNode n = params.path("report");
                if (n.isMissingNode() || n.isNull())
                    throw new IllegalArgumentException(needs("report_run"));
                yield n.asText();
            }
            case "report_remove", "report_delete" -> {
                JsonNode n = params.path("report");
                if (n.isMissingNode() || n.isNull())
                    throw new IllegalArgumentException(needs("report_remove"));
                yield n.asText();
            }
            case "version" -> null;
            case "help" -> null;
            case "status" -> null;
            default -> throw new IllegalArgumentException(RemovedTools.unknownMessage("tool", tool));
        };
    }

    // =========================================================================
    // Flag extraction
    // =========================================================================

    public static Map<String, String> extractFlags(String tool, JsonNode params) {
        Map<String, String> flags = new LinkedHashMap<>();
        switch (tool) {
            case "search" -> {
                addOptStrOrArray(flags, params, "source");
                addOptStr(flags, params, "type");
                addOptStr(flags, params, "ext");
                addOptStr(flags, params, "date_after");
                addOptStr(flags, params, "date_before");
                addOptStr(flags, params, "sort");
                addOptInt(flags, params, "limit");
                addOptInt(flags, params, "max_chunks");
                addOptStr(flags, params, "collapse");
                addOptStrOrArray(flags, params, "include_files");
                addOptStrOrArray(flags, params, "exclude_files");
                addOptStr(flags, params, "case_sensitive_files");
                addOptStr(flags, params, "facets");
            }
            case "search_by_filename", "find_files" -> {
                addOptStrOrArray(flags, params, "source");
                addOptInt(flags, params, "limit");
                addOptStr(flags, params, "count");
                addOptStr(flags, params, "detailed");
            }
            case "search_by_element", "find_element" -> {
                addOptStr(flags, params, "kind");
                addOptStrOrArray(flags, params, "source");
                addOptStr(flags, params, "members");
                addOptInt(flags, params, "limit");
            }
            case "search_regex", "grep" -> {
                addOptStrOrArray(flags, params, "source");
                addOptStr(flags, params, "fixed");
                addOptStr(flags, params, "ignore_case");
                addOptInt(flags, params, "limit");
                addOptStr(flags, params, "ext");
                addOptStr(flags, params, "non_utf8");
                addOptStr(flags, params, "count");
                addOptStr(flags, params, "index");
                addOptStr(flags, params, "profile");
            }
            case "search_recent", "recent" -> {
                addOptStrOrArray(flags, params, "source");
                addOptInt(flags, params, "limit");
            }
            case "search_count", "count" -> {
                addOptStrOrArray(flags, params, "source");
                addOptStr(flags, params, "type");
                addOptStr(flags, params, "ext");
            }
            case "read_file_lines" -> {
                addOptStr(flags, params, "uid");
                addOptInt(flags, params, "start_line");
                addOptInt(flags, params, "end_line");
                addOptInt(flags, params, "max_lines");
                addOptInt(flags, params, "context_lines");
                addOptStr(flags, params, "print_line_numbers");
            }
            case "read_outline", "outline" -> {
                addOptStr(flags, params, "uid");
                addOptInt(flags, params, "depth");
                addOptStr(flags, params, "kind");
                addOptStr(flags, params, "doc");
                addOptInt(flags, params, "limit");
            }
            case "read_element" -> {
                addOptStr(flags, params, "path");
                addOptStr(flags, params, "uid");
                addOptStr(flags, params, "kind");
                addOptStr(flags, params, "source");
                addOptInt(flags, params, "max_lines");
                addOptStr(flags, params, "print_line_numbers");
            }
            case "list_folder" -> {
                addOptStr(flags, params, "source");
                addOptStr(flags, params, "uid");
                addOptInt(flags, params, "depth");
            }
            case "source_list", "list_sources" -> {
                addOptStr(flags, params, "detailed");
            }
            case "report_add" -> {
                reqStr(flags, params, "description", "report_add");
                reqStr(flags, params, "sql", "report_add");
                addOptStr(flags, params, "params");
            }
            case "report_list" -> {
                addOptStr(flags, params, "sql");
            }
            case "report_run" -> {
                addOptStr(flags, params, "params");
                addOptInt(flags, params, "limit");
            }
            case "report_remove", "report_delete" -> {
            }
            case "version" -> {
            }
            case "help" -> {
                addOptStr(flags, params, "skill");
                addOptStr(flags, params, "reports");
                addOptStr(flags, params, "topic");
            }
            case "status" -> {
                addOptStr(flags, params, "source");
                addOptStr(flags, params, "details");
                addOptStr(flags, params, "tables");
                addOptStr(flags, params, "exact");
                addOptStr(flags, params, "json");
            }
            default -> throw new IllegalArgumentException(RemovedTools.unknownMessage("tool", tool));
        }
        return flags;
    }

    /** One template for missing/invalid parameters: tool, required params, full signature, sibling pointer. */
    static String needs(String tool) {
        return switch (tool) {
            case "search" -> "search needs: query. Usage: search(query, source?, type?, ext?, date_after?, date_before?, sort?, limit?, max_chunks?, collapse?, include_files?, exclude_files?, case_sensitive_files?, facets?). For a file name use search_by_filename(name).";
            case "search_by_filename", "find_files" -> "search_by_filename needs: name. Usage: search_by_filename(name, source?, limit?, count?, detailed?). To search file content use search(query).";
            case "search_by_element", "find_element" -> "search_by_element needs: name. Usage: search_by_element(name, kind?, source?, members?, limit?). Then read_file_lines(path, start_line=FROM, end_line=TO).";
            case "search_regex", "grep" -> "search_regex needs: pattern. Usage: search_regex(pattern, source?, fixed?, ignore_case?, limit?, ext?, non_utf8?, count?, index?, profile?). For ranked keyword search use search(query).";
            case "search_recent", "recent" -> "search_recent takes no required parameters. To read a file use read_file_lines(path).";
            case "search_count", "count" -> "search_count needs: query. Usage: search_count(query, source?, type?, ext?). For the matching chunks use search(query).";
            case "read_file_lines" -> "read_file_lines takes no required parameters.";
            case "read_outline", "outline" -> "read_outline takes no required parameters. Then read_file_lines(path, start_line=START, end_line=END) for one element; search_by_element(name) to find it by name.";
            case "read_element" -> "read_element needs: name. Usage: read_element(name, path?, uid?, kind?, source?, max_lines?, print_line_numbers?). For a plain range use read_file_lines.";
            case "list_folder" -> "list_folder takes no required parameters. To find a file by name use search_by_filename(name).";
            case "source_list", "list_sources" -> "source_list takes no required parameters. To search content use search(query).";
            case "report_add" -> "report_add needs: name, description, sql. Usage: report_add(name, description, sql, params?).";
            case "report_list" -> "report_list takes no required parameters.";
            case "report_run" -> "report_run needs: report. Usage: report_run(report, params?, limit?).";
            case "report_remove", "report_delete" -> "report_remove needs: report. Usage: report_remove(report).";
            case "version" -> "version takes no required parameters.";
            case "help" -> "help takes no required parameters.";
            case "status" -> "status takes no required parameters.";
            default -> RemovedTools.unknownMessage("tool", tool);
        };
    }
}
