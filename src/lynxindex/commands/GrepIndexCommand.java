// @file_purpose Implementation of command for hotword "grep_index"
// @keywords grep index trigram sidecar status build drop merge verify pending segments rebuild fix corpus grepidx
// Partially generated from commands/groups/*.def and commands/commands.jtl.
// To change hotword/description/parameters: edit commands/groups/*.def and regenerate with: ./run.sh generate
// To change command behavior: edit ONLY the manual sections in this file, which are marked with "//--jtl--"

package lynxindex.commands;
import lynxindex.*;

//--jtl--imports--begin--*
import java.io.IOException;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
//--jtl--imports--end--*

public class GrepIndexCommand extends Command {

    // Argument declarations (generated) 
    private final StringArg action = new StringArg("action", true, null, "status | build | drop | merge | verify");
    private final StringArg source = new StringArg("source", false, null, "Limit to this source (omit = all sources)");
    private final BooleanArg fix = new BooleanArg("fix", false, false, "With verify: rebuild the index of every source that fails (default false)");
    private final BooleanArg deep = new BooleanArg("deep", false, false, "With verify: also check every posting list of the segments, a full read of the index (default false)");

    public GrepIndexCommand() {
        super("index_regex", "Admin of the grep trigram index (CLI only): status, build, drop, merge and verify per source");
        args.setTextArgument(action);
        args.addFlag(source);
        args.addFlag(fix);
        args.addFlag(deep);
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
        String act = this.action.get() == null ? "" : this.action.get().trim().toLowerCase(Locale.ROOT);
        if (!List.of("status", "build", "drop", "merge", "verify").contains(act)) {
            console.printError("Unknown action '" + this.action.get() + "'. Use: status | build | drop | merge | verify");
            cli.setExitCode(1);
            return;
        }
        try {
            List<Projects.Entry> targets = targets(console);
            if (targets == null) {
                cli.setExitCode(1);
                return;
            }
            if (GrepIndexMaintainer.rootDir() == null) {
                console.printError("The database is not a file: there is no place for a grep index.");
                cli.setExitCode(1);
                return;
            }
            int chunkRows = Database.writeChunkRows(cli.getConfig());
            boolean ok = true;
            for (Projects.Entry p : targets) {
                switch (act) {
                    case "status" -> printStatus(console, GrepIndexAdmin.status(p));
                    case "build" -> ok &= build(console, p, chunkRows);
                    case "drop" -> {
                        GrepIndexMaintainer.drop(p.id(), () -> { });
                        console.println("Grep index of '" + p.name() + "' dropped (grep scans this source).");
                    }
                    case "merge" -> console.println("Grep index of '" + p.name() + "': "
                        + (GrepIndexMaintainer.merge(p.id(), true) ? "segments merged." : "nothing to merge (no complete index)."));
                    default -> ok &= verify(console, p, chunkRows);
                }
            }
            if (!ok) cli.setExitCode(1);
        } catch (IOException | SQLException e) {
            console.printError("Grep index error: " + e.getMessage());
            cli.setExitCode(1);
        }
//--jtl--execute--end--*
    }

//--jtl--helpers--begin--*
    /** The sources to work on: --source, else all of them; null after an error was printed. */
    private List<Projects.Entry> targets(ConsoleOutput console) throws SQLException {
        Projects projects = new Projects(Database.getConnection());
        String name = this.source.get();
        if (name == null || name.isBlank()) return Database.read(() -> projects.listAll());
        Projects.Entry p = Database.read(() -> projects.findByName(name.trim()));
        if (p == null) {
            console.printError("Source '" + name + "' not found. See " + PN.list_sources + ".");
            return null;
        }
        return new ArrayList<>(List.of(p));
    }

    private static void printStatus(ConsoleOutput console, GrepIndexAdmin.Status s) {
        long total = s.docs() + s.deletedDocs();
        console.println(String.format("%-24s %-9s files=%d docs=%d segments=%d deleted=%d (%.1f%%) pending=%d size=%s built=%s%s",
            s.source(), s.state(), s.files(), s.docs(), s.segments(), s.deletedDocs(),
            total == 0 ? 0.0 : 100.0 * s.deletedDocs() / total, s.pending(), size(s.bytes()),
            s.builtAt() > 0 ? Instant.ofEpochMilli(s.builtAt()).toString() : "-",
            s.note() == null ? "" : "  (" + s.note() + ")"));
    }

    private static String size(long bytes) {
        if (bytes >= 10L << 20) return (bytes >> 20) + " MB";
        if (bytes >= 10L << 10) return (bytes >> 10) + " KB";
        return bytes + " B";
    }

    private boolean build(ConsoleOutput console, Projects.Entry p, int chunkRows) throws IOException, SQLException {
        console.printInfo("Building the grep index of '" + p.name() + "' ...");
        long[] last = {System.currentTimeMillis()};
        GrepIndexAdmin.BuildResult b = GrepIndexAdmin.build(p, () -> { }, chunkRows, done -> {
            long now = System.currentTimeMillis();
            if (now - last[0] >= 5000) {
                last[0] = now;
                console.printInfo("  " + p.name() + ": " + done + " file(s) indexed");
            }
        });
        console.println(String.format("Grep index of '%s' built: %d file(s) (%d unreadable, indexed as empty), %d segment(s), %s, %.1f s",
            b.source(), b.files(), b.unreadable(), b.segments(), size(b.bytes()), b.millis() / 1000.0));
        return true;
    }

    /** Verifies one source; with --fix a failing source is rebuilt and verified again. False while a problem remains. */
    private boolean verify(ConsoleOutput console, Projects.Entry p, int chunkRows) throws IOException, SQLException {
        GrepIndexAdmin.VerifyResult r = GrepIndexAdmin.verify(p, Boolean.TRUE.equals(this.deep.get()));
        printVerify(console, r);
        if (r.ok() || !Boolean.TRUE.equals(this.fix.get())) return r.ok();
        console.printInfo("Rebuilding the grep index of '" + p.name() + "' (--fix) ...");
        build(console, p, chunkRows);
        r = GrepIndexAdmin.verify(p, Boolean.TRUE.equals(this.deep.get()));
        printVerify(console, r);
        return r.ok();
    }

    private static void printVerify(ConsoleOutput console, GrepIndexAdmin.VerifyResult r) {
        String line = String.format("%-24s %-9s files=%d docs=%d pending=%d  missing=%d stale=%d duplicate=%d hash_mismatch=%d%s",
            r.source(), r.state(), r.files(), r.docs(), r.pending(), r.missing(), r.stale(), r.duplicates(), r.hashMismatch(),
            r.note() == null ? "" : "  (" + r.note() + ")");
        if (r.ok()) console.println(line + "  OK");
        else console.printError(line + "  MISMATCH");
    }

    /** The command takes short gate units itself and reads files outside the gate. */
    @Override
    public boolean isChunked() { return true; }

    /** A build stops between two pages of files and stays unfinished (grep scans that source). */
    @Override
    public boolean isCancellable() { return true; }
//--jtl--helpers--end--*

    // Internal name (the entity name; hidden alias, never listed), group and aliases (generated from
    // command(...) / group(...) / alias(...) in commands/groups/*.def)
    @Override
    public String getInternalName() {
        return "grep_index";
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
