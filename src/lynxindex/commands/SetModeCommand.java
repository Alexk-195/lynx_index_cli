// @file_purpose Implementation of command for hotword "set_mode"
// @keywords mode output format plain ANSI color decorator
// Partially generated from commands/groups/*.def and commands/commands.jtl.
// To change hotword/description/parameters: edit commands/groups/*.def and regenerate with: ./run.sh generate
// To change command behavior: edit ONLY the manual sections in this file, which are marked with "//--jtl--"

package lynxindex.commands;
import lynxindex.*;

//--jtl--imports--begin--*
//--jtl--imports--end--*

public class SetModeCommand extends Command {

    // Argument declarations (generated) 
    private final StringArg mode = new StringArg("mode", true, null, "Output mode: default or plain");

    public SetModeCommand() {
        super("set_mode", "Switch output mode for the session (default|plain)");
        args.setTextArgument(mode);
    }

    /**
     * User-editable command body. The Arg<T> fields above are populated by
     * the base-class dispatcher before this method is called; read values
     * via {@code <name>.get()}.
     */
    @Override
    protected void executeImpl(LynxIndexCLI cli) {
//--jtl--execute--begin--*
        String modeArg = this.mode.get();
        ConsoleOutput console = cli.getConsole();
        switch (modeArg.toLowerCase()) {
            case "plain":
                console.setOutputMode(ConsoleOutput.OutputMode.PLAIN);
                console.println("Output mode: plain");
                break;
            case "default":
                console.setOutputMode(ConsoleOutput.OutputMode.DEFAULT);
                console.printSuccess("Output mode: default");
                break;
            default:
                console.printError("Unknown mode '" + modeArg + "'. Use: default, plain");
        }
//--jtl--execute--end--*
    }

//--jtl--helpers--begin--*
//--jtl--helpers--end--*

    // Internal name (the entity name; hidden alias, never listed), group and aliases (generated from
    // command(...) / group(...) / alias(...) in commands/groups/*.def)
    @Override
    public String getInternalName() {
        return "set_mode";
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
