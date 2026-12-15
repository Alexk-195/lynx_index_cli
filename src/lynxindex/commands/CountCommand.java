// @file_purpose Implementation of command for hotword "count"
// @keywords count search matches facet breakdown triage statistics
// Partially generated from commands/groups/*.def and commands/commands.jtl.
// To change hotword/description/parameters: edit commands/groups/*.def and regenerate with: ./run.sh generate
// To change command behavior: edit ONLY the manual sections in this file, which are marked with "//--jtl--"

package lynxindex.commands;
import lynxindex.*;

//--jtl--imports--begin--*
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
//--jtl--imports--end--*

public class CountCommand extends Command {

    // Argument declarations (generated) 
    private final StringArg query = new StringArg("query", true, null, "Full-text search query to count matches for");
    private final StringArg source = new StringArg("source", false, null, "Filter by source/project — single, comma-separated, or JSON array");
    private final StringArg type = new StringArg("type", false, null, "Filter by content type: code|docs|book|example");
    private final StringArg ext = new StringArg("ext", false, null, "Filter by file extension (e.g. .c or .py)");

    public CountCommand() {
        super("search_count", "Count search matches and break them down by source, type, and extension — token-cheap triage before pulling snippets");
        args.setTextArgument(query);
        args.addFlag(source);
        args.addFlag(type);
        args.addFlag(ext);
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
        LynxIndexConfiguration config = cli.getConfig();

        String queryStr = this.query.get();
        String sourceName = this.source.get();
        String typeName = this.type.get();
        String extName = this.ext.get();

        try {
            String srcErr = Projects.checkSources(sourceName);
            if (srcErr != null) { console.printError(srcErr); return; }
        } catch (java.sql.SQLException e) {
            console.printError("Database error: " + e.getMessage()); return;
        }

        MeiliClient meili = MeiliClient.fromConfig(config);
        if (!meili.isReachable()) {
            console.printError("Meilisearch is not reachable at " + config.meili_host
                + ". Start Meilisearch and retry.");
            return;
        }

        String filter = SearchCommand.buildFilter(sourceName, typeName, extName);

        MeiliClient.FacetResult facets;
        try {
            // "frequency" = the candidate set of search, so these counts equal search's facet line (ticket 2590)
            facets = meili.queryFacets(config.meili_index_name, queryStr, filter,
                List.of("source", "type", "ext"), SearchCommand.MATCHING_STRATEGY);
        } catch (IOException e) {
            console.printError("Count error: " + e.getMessage());
            return;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            console.printError("Count interrupted.");
            return;
        }

        long total = facets.total();
        console.println("query: " + queryStr);
        console.println("total matches: " + total);
        if (total == 0) return;

        printFacet(console, "SOURCE", facets.distributions().get("source"));
        printFacet(console, "TYPE",   facets.distributions().get("type"));
        printFacet(console, "EXT",    facets.distributions().get("ext"));
//--jtl--execute--end--*
    }

//--jtl--helpers--begin--*
    /** Prints one facet's value→count distribution as a small table (skipped if empty). */
    private static void printFacet(ConsoleOutput console, String label, Map<String, Long> dist) {
        if (dist == null || dist.isEmpty()) return;
        List<ConsoleOutput.TableColumn> cols = List.of(
            new ConsoleOutput.TableColumn(label, 40),
            new ConsoleOutput.TableColumn("MATCHES", 10)
        );
        // Sort by count descending for readability
        List<Map.Entry<String, Long>> entries = new ArrayList<>(dist.entrySet());
        entries.sort((a, b) -> Long.compare(b.getValue(), a.getValue()));
        List<ConsoleOutput.TableRow> rows = new ArrayList<>();
        for (Map.Entry<String, Long> e : entries) {
            rows.add(new ConsoleOutput.TableRow(List.of(e.getKey(), String.valueOf(e.getValue()))));
        }
        console.printTable(cols, rows, null);
    }
//--jtl--helpers--end--*

    // Internal name (the entity name; hidden alias, never listed), group and aliases (generated from
    // command(...) / group(...) / alias(...) in commands/groups/*.def)
    @Override
    public String getInternalName() {
        return "count";
    }

    @Override
    public String getGroup() {
        return "search";
    }

    @Override
    public String getGroupTitle() {
        return "Search";
    }

}
