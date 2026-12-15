// @file_purpose Implementation of command for hotword "duplicates"
// @keywords duplicates duplicate identical files hash CRC32 copies wasted bytes dedupe
// Partially generated from commands/groups/*.def and commands/commands.jtl.
// To change hotword/description/parameters: edit commands/groups/*.def and regenerate with: ./run.sh generate
// To change command behavior: edit ONLY the manual sections in this file, which are marked with "//--jtl--"

package lynxindex.commands;
import lynxindex.*;

//--jtl--imports--begin--*
import java.sql.SQLException;
import java.util.List;
//--jtl--imports--end--*

public class DuplicatesCommand extends Command {

    // Argument declarations (generated) 
    private final StringArg source = new StringArg("source", false, null, "Limit to this source/project (single name); omit to scan all sources, duplicates are then found within and across sources");
    private final IntegerArg min_size = new IntegerArg("min_size", false, 1, "Ignore files smaller than this many bytes (default 1: empty files are skipped)");
    private final IntegerArg limit = new IntegerArg("limit", false, 50, "Maximum number of duplicate groups to list (default 50)");
    private final BooleanArg json = new BooleanArg("json", false, false, "Emit machine-readable JSON output");

    public DuplicatesCommand() {
        super("read_duplicates", "List groups of identical files (same CRC32 hash and size), biggest waste first; one source or all");
        args.addFlag(source);
        args.addFlag(min_size);
        args.addFlag(limit);
        args.addFlag(json);
    }

    /**
     * User-editable command body. The Arg<T> fields above are populated by
     * the base-class dispatcher before this method is called; read values
     * via {@code <name>.get()}.
     */
    @Override
    protected void executeImpl(LynxIndexCLI cli) {
//--jtl--execute--begin--*
        ConsoleOutput console = cli.getConsole();
        String sourceName = this.source.get();
        long minSize = this.min_size.get() != null ? this.min_size.get() : 1;
        int limitVal = this.limit.get() != null ? this.limit.get() : 50;
        boolean asJson = Boolean.TRUE.equals(this.json.get());
        try {
            String srcErr = Projects.checkSources(sourceName);
            if (srcErr != null) { console.printError(srcErr); return; }
            List<String> sources = SearchCommand.parseSources(sourceName);
            NodeDuplicates dups = new NodeDuplicates(Database.getConnection());
            List<NodeDuplicates.Group> groups = dups.findGroups(sources, minSize, limitVal);
            NodeDuplicates.Totals totals = dups.totals(sources, minSize);
            long nullHash = dups.countNullHash(sources);
            StringBuilder out = new StringBuilder();
            if (asJson) out.append("{\"groups\":[");
            boolean first = true;
            for (NodeDuplicates.Group g : groups) {
                List<String> paths = dups.groupPaths(sources, g, MAX_FILES_PER_GROUP);
                if (asJson) {
                    if (!first) out.append(',');
                    appendJsonGroup(out, g, paths);
                } else {
                    appendTextGroup(out, g, paths);
                }
                first = false;
            }
            if (asJson) {
                out.append("],\"total_groups\":").append(totals.groups())
                   .append(",\"total_files\":").append(totals.files())
                   .append(",\"total_wasted_bytes\":").append(totals.wasted())
                   .append(",\"null_hash_files\":").append(nullHash).append('}');
                console.println(out.toString());
                return;
            }
            console.println(out.toString().stripTrailing());
            console.println(String.format("duplicates: %d group(s), %d file(s), %d byte(s) wasted%s",
                totals.groups(), totals.files(), totals.wasted(),
                totals.groups() > groups.size() ? " (showing " + groups.size() + " groups, raise --limit)" : ""));
            if (nullHash > 0) {
                console.printWarning(nullHash + " file(s) have no hash (hash IS NULL) and were not compared"
                    + " (not comparable); run " + PN.refresh + " --source <name> to store their hash and repeat.");
            }
        } catch (SQLException e) {
            console.printError("Database error: " + e.getMessage());
        }
//--jtl--execute--end--*
    }

//--jtl--helpers--begin--*
    private static final int MAX_FILES_PER_GROUP = 20;

    private static void appendTextGroup(StringBuilder out, NodeDuplicates.Group g, List<String> paths) {
        out.append(String.format("hash %08x  size %d B  copies %d  wasted %d B%n",
            g.hash(), g.size(), g.copies(), g.wasted()));
        for (String p : paths) out.append("  ").append(p).append('\n');
        if (g.copies() > paths.size()) out.append("  ... ").append(g.copies() - paths.size()).append(" more\n");
        out.append('\n');
    }

    private static void appendJsonGroup(StringBuilder out, NodeDuplicates.Group g, List<String> paths) {
        out.append(String.format("{\"hash\":\"%08x\",\"size\":%d,\"copies\":%d,\"wasted_bytes\":%d,\"paths\":[",
            g.hash(), g.size(), g.copies(), g.wasted()));
        for (int i = 0; i < paths.size(); i++) {
            if (i > 0) out.append(',');
            out.append('"').append(paths.get(i).replace("\\", "\\\\").replace("\"", "\\\"")).append('"');
        }
        out.append("],\"more\":").append(g.copies() - paths.size()).append('}');
    }
//--jtl--helpers--end--*

    // Internal name (the entity name; hidden alias, never listed), group and aliases (generated from
    // command(...) / group(...) / alias(...) in commands/groups/*.def)
    @Override
    public String getInternalName() {
        return "duplicates";
    }

    @Override
    public String getGroup() {
        return "read";
    }

    @Override
    public String getGroupTitle() {
        return "Read";
    }

}
