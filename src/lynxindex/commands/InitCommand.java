// @file_purpose Implementation of command for hotword "init"
// @keywords init bootstrap project Meilisearch database schema setup
// Partially generated from commands/groups/*.def and commands/commands.jtl.
// To change hotword/description/parameters: edit commands/groups/*.def and regenerate with: ./run.sh generate
// To change command behavior: edit ONLY the manual sections in this file, which are marked with "//--jtl--"

package lynxindex.commands;
import lynxindex.*;

//--jtl--imports--begin--*
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
//--jtl--imports--end--*

public class InitCommand extends Command {

    // Argument declarations (generated) 
    private final PathArg config_out = new PathArg("config_out", false, null, "Optional path to write a starter configuration JSON");
    private final BooleanArg force = new BooleanArg("force", false, false, "Overwrite the config file at --config_out if it already exists");

    public InitCommand() {
        super("index_init", "Bootstrap a project: ensure the Meilisearch index exists, confirm the database, and optionally scaffold a config file");
        args.addFlag(config_out);
        args.addFlag(force);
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
        Connection conn = Database.getConnection();

        // 1. Confirm the database
        console.println("Database : " + Database.getPath());
        try {
            console.println("Schema   : v" + Database.read(() -> readUserVersion(conn))
                + " (expected v" + DatabaseSchema.SCHEMA_VERSION + ")");
        } catch (SQLException e) {
            console.printError("Database error: " + e.getMessage());
        }

        // 2. Optionally scaffold a starter config
        String configOut = this.config_out.get();
        if (configOut != null && !configOut.isBlank()) {
            Path outPath = Path.of(configOut);
            boolean overwrite = Boolean.TRUE.equals(this.force.get());
            if (Files.exists(outPath) && !overwrite) {
                console.printWarning("Config exists, not overwriting: " + outPath
                    + " (use --force to replace)");
            } else {
                try {
                    LynxIndexConfiguration.writeConfigFile(outPath, config.toJson());
                    console.printSuccess("Wrote starter config: " + outPath.toAbsolutePath());
                } catch (IOException e) {
                    console.printError("Failed to write config: " + e.getMessage());
                }
            }
        }

        // 3. Ensure the Meilisearch index exists with the project schema
        MeiliClient meili = MeiliClient.fromConfig(config);
        if (meili.isReachable()) {
            try {
                meili.ensureIndexWithSettings(config.meili_index_name);
                console.printSuccess("Meilisearch index '" + config.meili_index_name
                    + "' ready at " + config.meili_host + ".");
            } catch (IOException e) {
                console.printError("Meilisearch error: " + e.getMessage());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                console.printError("Interrupted while configuring Meilisearch.");
            }
        } else {
            console.printWarning("Meilisearch not reachable at " + config.meili_host
                + " — start it, then re-run " + PN.init + " (or " + PN.reindex + ") to create the index.");
        }

        // 4. Next steps
        console.println();
        console.printInfo("Next: index a source with "
            + "'" + PN.refresh + " --dir /path/to/repo --source <name>', then '" + PN.search + " \"<query>\"'.");
//--jtl--execute--end--*
    }

//--jtl--helpers--begin--*
    /** Ticket 1975: one read unit; the config write and Meilisearch setup hold no gate. */
    @Override
    public boolean isChunked() { return true; }

    private static int readUserVersion(Connection conn) throws SQLException {
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("PRAGMA user_version")) {
            return rs.next() ? rs.getInt(1) : -1;
        }
    }
//--jtl--helpers--end--*

    // Internal name (the entity name; hidden alias, never listed), group and aliases (generated from
    // command(...) / group(...) / alias(...) in commands/groups/*.def)
    @Override
    public String getInternalName() {
        return "init";
    }

    @Override
    public String getGroup() {
        return "index";
    }

    @Override
    public String getGroupTitle() {
        return "Index";
    }

}
