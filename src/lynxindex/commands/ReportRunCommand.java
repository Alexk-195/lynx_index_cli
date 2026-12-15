// @file_purpose Implementation of command for hotword "report_run"
// @keywords report run execute id name params table rows
// Partially generated from commands/groups/*.def and commands/commands.jtl.
// To change hotword/description/parameters: edit commands/groups/*.def and regenerate with: ./run.sh generate
// To change command behavior: edit ONLY the manual sections in this file, which are marked with "//--jtl--"

package lynxindex.commands;
import lynxindex.*;

//--jtl--imports--begin--*
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.Map;
//--jtl--imports--end--*

public class ReportRunCommand extends Command {

    // Argument declarations (generated) 
    private final StringArg report = new StringArg("report", true, null, "Report id (number) or unique name");
    private final StringArg params = new StringArg("params", false, null, "JSON object (or name=value,name2=value2 on the CLI) with a value for every declared parameter, e.g. {\"source\":\"linux\",\"min_size\":1000}");
    private final IntegerArg limit = new IntegerArg("limit", false, 200, "Maximum rows returned (default 200, hard cap 1000)");

    public ReportRunCommand() {
        super("report_run", "Run a stored report by id or name and print the rows as a text table (row cap and timeout apply)");
        args.setTextArgument(report);
        args.addFlag(params);
        args.addFlag(limit);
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
        try {
            Reports.Entry r = new Reports(Database.getConnection()).findByIdOrName(report.get());
            if (r == null) {
                console.printError("No report '" + report.get() + "' (list them with " + PN.report_list + ")");
                return;
            }
            Integer lim = limit.get();
            console.println(ReportSql.run(Database.getPath(), r.sql(), ReportSql.parseParams(r.params()),
                parseValues(params.get()), lim == null ? ReportSql.DEFAULT_LIMIT : lim, ReportSql.TIMEOUT_MS));
        } catch (ReportSql.Rejected e) {
            console.printError("Rejected: " + e.getMessage());
        } catch (SQLException e) {
            console.printError("SQL error: " + e.getMessage());
        }
//--jtl--execute--end--*
    }

//--jtl--helpers--begin--*
    /** Parses {@code {"name":"value",...}} (strings, numbers, booleans) or {@code name=value,...} into text values; empty text means none. */
    private static Map<String, String> parseValues(String json) throws ReportSql.Rejected {
        Map<String, String> out = new LinkedHashMap<>();
        if (json == null || json.isBlank()) return out;
        String trimmed = json.strip();
        if (!trimmed.startsWith("{")) {
            // CLI-friendly form: name=value,name2=value2 (use the JSON form for values that contain a comma)
            for (String pair : trimmed.split(",")) {
                int eq = pair.indexOf('=');
                if (eq <= 0) throw new ReportSql.Rejected("params: write {\"name\":\"value\"} or name=value,name2=value2");
                out.put(pair.substring(0, eq).strip().toLowerCase(java.util.Locale.ROOT), pair.substring(eq + 1).strip());
            }
            return out;
        }
        try {
            com.fasterxml.jackson.databind.JsonNode node = new com.fasterxml.jackson.databind.ObjectMapper().readTree(json);
            if (node == null || !node.isObject()) throw new ReportSql.Rejected("params must be a JSON object, e.g. {\"source\":\"linux\"}");
            var it = node.properties().iterator();
            while (it.hasNext()) {
                var e = it.next();
                if (e.getValue().isContainerNode() || e.getValue().isNull()) {
                    throw new ReportSql.Rejected("parameter '" + e.getKey() + "' must be a string, number or boolean");
                }
                out.put(e.getKey().toLowerCase(java.util.Locale.ROOT), e.getValue().asText());
            }
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new ReportSql.Rejected("params is not valid JSON: " + e.getOriginalMessage());
        }
        return out;
    }
//--jtl--helpers--end--*

    // Internal name (the entity name; hidden alias, never listed), group and aliases (generated from
    // command(...) / group(...) / alias(...) in commands/groups/*.def)
    @Override
    public String getInternalName() {
        return "report_run";
    }

    @Override
    public String getGroup() {
        return "report";
    }

    @Override
    public String getGroupTitle() {
        return "Reports";
    }

}
