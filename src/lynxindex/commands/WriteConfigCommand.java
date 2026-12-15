// @file_purpose Implementation of command for hotword "write_config"
// @keywords write config export JSON configuration settings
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
//--jtl--imports--end--*

public class WriteConfigCommand extends Command {

    // Argument declarations (generated) 
    private final PathArg output = new PathArg("output", false, null, "Output file path for the configuration JSON (omit = configuration.json)");

    public WriteConfigCommand() {
        super("write_config", "Export current configuration to a JSON file");
        args.addFlag(output);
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

        String outputPath = this.output.get();
        if (outputPath == null || outputPath.isEmpty()) {
            outputPath = "configuration.json";
        }

        try {
            Path outPath = Path.of(outputPath);
            String jsonConfig = config.toJson();
            LynxIndexConfiguration.writeConfigFile(outPath, jsonConfig);
            console.printSuccess("Configuration written to: " + outPath.toAbsolutePath());
            console.println("You can use this file with: ./run.sh run --config " + outPath.toAbsolutePath());
        } catch (IOException e) {
            console.printError("Failed to write configuration: " + e.getMessage());
        }
//--jtl--execute--end--*
    }

//--jtl--helpers--begin--*
    /** Ticket 1975: touches no DB; the file write holds no gate. */
    @Override
    public boolean isChunked() { return true; }
//--jtl--helpers--end--*

    // Internal name (the entity name; hidden alias, never listed), group and aliases (generated from
    // command(...) / group(...) / alias(...) in commands/groups/*.def)
    @Override
    public String getInternalName() {
        return "write_config";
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
