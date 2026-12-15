// @file_purpose Implementation of command for hotword "help"
// @keywords help reference documentation guide quick-reference usage
// Partially generated from commands/groups/*.def and commands/commands.jtl.
// To change hotword/description/parameters: edit commands/groups/*.def and regenerate with: ./run.sh generate
// To change command behavior: edit ONLY the manual sections in this file, which are marked with "//--jtl--"

package lynxindex.commands;
import lynxindex.*;

//--jtl--imports--begin--*
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
//--jtl--imports--end--*

public class HelpCommand extends Command {

    // Argument declarations (generated) 
    private final BooleanArg skill = new BooleanArg("skill", false, false, "Return the full lynx-search agent skill (SKILL.md, verbatim, YAML front matter included) instead of the quick reference");
    private final BooleanArg reports = new BooleanArg("reports", false, false, "Return the guide for writing reports (docs/reports.md, verbatim): views and columns, parameters, limits, what is rejected, examples, performance tips");
    private final StringArg topic = new StringArg("topic", false, null, "Return one help topic (the details the lynx-search skill leaves out): problems, limits, exact-text, structure, results, uids, migration; an unknown name lists the topics");

    public HelpCommand() {
        super("help", "Return a compact quick-reference: tools, project-prefixed path format, search->read_file_lines workflow, source parameter rules, and valid sort fields; --skill true returns the full lynx-search agent skill (SKILL.md); --reports true returns the guide for writing reports (docs/reports.md); --topic <name> returns one help topic of the skill details (docs/help_topics.md)");
        args.addFlag(skill);
        args.addFlag(reports);
        args.addFlag(topic);
    }

    /**
     * User-editable command body. The Arg<T> fields above are populated by
     * the base-class dispatcher before this method is called; read values
     * via {@code <name>.get()}.
     */
    @Override
    protected void executeImpl(LynxIndexCLI cli) {
//--jtl--execute--begin--*
        if (Boolean.TRUE.equals(skill.get())) {
            printSkill(cli);
            return;
        }
        if (Boolean.TRUE.equals(reports.get())) {
            printReportsGuide(cli);
            return;
        }
        String topicName = topic.get();
        if (topicName != null && !topicName.isBlank()) {
            printTopic(cli, topicName.trim());
            return;
        }
        cli.getConsole().println(REFERENCE);
//--jtl--execute--end--*
    }

//--jtl--helpers--begin--*
    // The bundled files are loaded by BundledResources, the one source shared with the MCP skills (ticket 2870).

    /** Prints SKILL.md byte-for-byte (no added newline); a missing file gives a one-line error. */
    private void printSkill(LynxIndexCLI cli) {
        byte[] bytes;
        try {
            bytes = BundledResources.skill();
        } catch (IOException e) {
            cli.getConsole().printError("lynx-search skill file not available: " + e.getMessage());
            cli.setExitCode(1);
            return;
        }
        cli.getConsole().getOut().write(bytes, 0, bytes.length);
        cli.getConsole().getOut().flush();
    }

    /**
     * Prints one {@code ## <topic>} section of docs/help_topics.md (heading line included, ticket 3310). An unknown name prints the
     * topic list and sets exit code 1.
     */
    private void printTopic(LynxIndexCLI cli, String name) {
        String text;
        try {
            text = new String(BundledResources.helpTopics(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            cli.getConsole().printError("help topics not available: " + e.getMessage());
            cli.setExitCode(1);
            return;
        }
        List<String> names = new ArrayList<>();
        String wanted = name.toLowerCase(Locale.ROOT);
        StringBuilder section = null;
        for (String line : text.split("\n", -1)) {
            if (line.startsWith("## ")) {
                if (section != null) {
                    break;
                }
                String id = line.substring(3).trim();
                names.add(id);
                if (id.equals(wanted)) {
                    section = new StringBuilder();
                }
            }
            if (section != null) {
                section.append(line).append('\n');
            }
        }
        if (section != null) {
            cli.getConsole().getOut().print(section.toString().stripTrailing() + "\n");
            cli.getConsole().getOut().flush();
            return;
        }
        cli.getConsole().printError("Unknown help topic '" + name + "'. Topics: " + String.join(", ", names));
        cli.setExitCode(1);
    }

    /** Prints docs/reports.md byte-for-byte; a missing file gives a one-line error. */
    private void printReportsGuide(LynxIndexCLI cli) {
        byte[] bytes;
        try {
            bytes = BundledResources.reportsGuide();
        } catch (IOException e) {
            cli.getConsole().printError("report guide not available: " + e.getMessage());
            cli.setExitCode(1);
            return;
        }
        cli.getConsole().getOut().write(bytes, 0, bytes.length);
        cli.getConsole().getOut().flush();
    }

    private static final String REFERENCE =
        "LYNX_INDEX QUICK REFERENCE\n" +
        "==========================\n" +
        "\n" +
        "TOOLS\n" +
        String.format("  %-51s%s\n", PN.help + "()", "This reference") +
        "  " + PN.search + "(query, source?, type?, ext?, date_after?, date_before?, sort?, limit?, max_chunks?, collapse?,\n" +
        "         include_files?, exclude_files?, case_sensitive_files?)\n" +
        "                                                     Keyword search; returns UID (chunk UID C-...) | PATH | LINES | SNIPPET | MATCHES\n" +
        String.format("  %-51s%s\n", PN.count + "(query, source?, type?, ext?)", "Matches per source/type/extension, no snippets; use first when unsure which source") +
        "  " + PN.grep + "(pattern, source?, fixed?, ignore_case?, limit?, non_utf8?, count?, profile?)\n" +
        "                                                     Exact/regex/case-sensitive match over file content ON DISK; path:line:text rows; fixed=true: literal\n" +
        String.format("  %-54s%s\n", PN.find_files + "(name, source?, limit?, count?, detailed?)", "Filename substring search; columns UID (file UID F-...) FILENAME PATH; count=true: matches per source; detailed=true adds columns SIZE (stored bytes) and HASH (stored CRC32 hex, - if skipped); files too large or binary are listed as [skipped: REASON] (no content search)") +
        String.format("  %-54s%s\n", PN.find_element + "(name, kind?, source?, members?, limit?)", "Definition of a class/function/method/field by simple or qualified name; path:FROM-TO kind name; then " + PN.read_file_lines) +
        "  " + PN.read_file_lines + "(path?, uid?, start_line?, end_line?, max_lines?, context_lines?, print_line_numbers?)\n" +
        "                                                     Numbered lines by PATH or UID: C- UID = search hit + context_lines; F- UID or path = whole file (max_lines, default 500) or start_line/end_line\n" +
        String.format("  %-82s%s\n", PN.read_element + "(name, path?, uid?, kind?, source?, max_lines?, print_line_numbers?)", "Source of one class/function/method by name with its doc comment and line numbers") +
        String.format("  %-51s%s\n", PN.outline + "(path?, uid?, depth?, kind?, doc?, limit?)", "Structure of a file as an indented tree: kind name START-END; then " + PN.read_file_lines) +
        String.format("  %-44s%s\n", PN.list_folder + "(path?, source?, uid?, depth?)", "Browse folder/file graph") +
        String.format("  %-51s%s\n", PN.list_sources + "(detailed?)", "List all indexed corpora (detailed=true adds file/chunk counts)") +
        String.format("  %-51s%s\n", PN.report_list + "() / " + PN.report_run + "(report, params?)", "Stored reports: list, run by id or name (params JSON); " + PN.report_add + "(name, description, sql, params?) adds one, " + PN.report_delete + "(report) removes it. Writing reports: " + PN.help + "(reports=true)") +
        String.format("  %-51s%s\n", PN.version + "()", "Print application version") +
        "\n" +
        "SKILL VERSION CHECK\n" +
        "  The lynx-search skill names its version in its front matter (version:). Once per session call " + PN.version + "(); if the\n" +
        "  MAJOR.MINOR.PATCH differs, the skill is outdated: reload it (skills/get on hosts with MCP skills, else " + PN.help + "(skill=true)).\n" +
        "  Skip the check when the host loaded the skill from this server over MCP (skill://lynx-search/SKILL.md): it is current.\n" +
        "\n" +
        "UIDS\n" +
        "  Tools print short ids with a check character: F-1A2B3 = file or folder, C-4D5E6 = chunk. Pass them as uid (" + PN.read_file_lines + ",\n" +
        "  " + PN.read_element + ", " + PN.outline + ", " + PN.list_folder + "); " + PN.read_file_lines + " needs the prefix, the others also accept a plain file number. A C- UID given to\n" +
        "  " + PN.outline + ", " + PN.read_element + " or " + PN.list_folder + " uses the chunk's file (a Hint line comes first). 'invalid UID' = typo. A UID is valid only\n" +
        "  for the database it was printed from; after a refresh a chunk UID can be unknown or moved: search again.\n" +
        "\n" +
        "PATH FORMAT\n" +
        "  All file paths are project-prefixed: <source>/<relative-path>\n" +
        "  Examples: linux/fs/read_file.c   myrepo/src/main.py\n" +
        "  Tip: call " + PN.list_sources + "() to discover source names, then " + PN.list_folder + "(<source>) to navigate.\n" +
        "\n" +
        "TYPICAL WORKFLOW\n" +
        "  1. " + PN.search + "(\"kmalloc\")                        -> hits: UID=C-1A2B3 path=linux/mm/slab.c lines=120-140\n" +
        "  2. " + PN.read_file_lines + "(uid=\"C-1A2B3\", context_lines=20)  -> chunk text + 20 lines of context above/below\n" +
        "  3. " + PN.read_file_lines + "(\"linux/mm/slab.c\", start_line=100, end_line=160)  -> exact lines when you know the range\n" +
        "\n" +
        "SOURCE PARAMETER\n" +
        "  " + PN.search + ", " + PN.count + ", " + PN.grep + ", " + PN.find_files + " : single string \"linux\"  OR  comma-separated \"linux,myrepo\"  OR  JSON array [\"linux\",\"myrepo\"]\n" +
        "  " + PN.list_folder + "   : single string only\n" +
        "\n" +
        "SORT FIELDS (" + PN.search + " --sort)\n" +
        "  Format: field:asc or field:desc\n" +
        "  Valid fields: mtime  size_bytes  line_count  version_num  path_depth  start_line\n" +
        "  Example: sort=mtime:desc  (newest files first)\n";
//--jtl--helpers--end--*

    // Internal name (the entity name; hidden alias, never listed), group and aliases (generated from
    // command(...) / group(...) / alias(...) in commands/groups/*.def)
    @Override
    public String getInternalName() {
        return "help";
    }

    @Override
    public String getGroup() {
        return "system";
    }

    @Override
    public String getGroupTitle() {
        return "System";
    }

}
