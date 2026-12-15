// @file_purpose Implementation of command for hotword "add_source"
// @keywords add source project index walk chunk Meilisearch sync
// Partially generated from commands/groups/*.def and commands/commands.jtl.
// To change hotword/description/parameters: edit commands/groups/*.def and regenerate with: ./run.sh generate
// To change command behavior: edit ONLY the manual sections in this file, which are marked with "//--jtl--"

package lynxindex.commands;
import lynxindex.*;

//--jtl--imports--begin--*
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import lynxindex.refresh.RefreshResult;
//--jtl--imports--end--*

public class AddSourceCommand extends Command {

    // Argument declarations (generated) 
    private final PathArg dir = new PathArg("dir", true, null, "Root directory of the repo/corpus to index");
    private final StringArg source = new StringArg("source", true, null, "Name for the new source/project (must not already exist)");
    private final IntegerArg max_file_kb = new IntegerArg("max_file_kb", false, null, "Skip files larger than this size in KB (0 = no limit). Remembered per source: omit it to reuse the source's stored limit (512 if none was ever given)");
    private final StringArg description = new StringArg("description", false, null, "Optional free-text description of what the source contains (max 300 characters); shown by source_list");
    private final StringArg h_language = new StringArg("h_language", false, null, "Language of the source's .h files: c (default when unset) or cpp; stored per source");
    private final BooleanArg skip_index = new BooleanArg("skip_index", false, false, "Only register the source (name, root directory, size limit, description); index nothing now - run refresh --source <name> or let auto-refresh do it later");

    public AddSourceCommand() {
        super("source_add", "Add a NEW source/project: index a directory into SQLite + Meilisearch for the first time");
        args.setTextArgument(dir);
        args.addFlag(source);
        args.addFlag(max_file_kb);
        args.addFlag(description);
        args.addFlag(h_language);
        args.addFlag(skip_index);
    }

    /**
     * User-editable command body. The Arg<T> fields above are populated by
     * the base-class dispatcher before this method is called; read values
     * via {@code <name>.get()}.
     */
    @Override
    protected void executeImpl(LynxIndexCLI cli) {
//--jtl--execute--begin--*
        addSource(cli, this.dir.get(), this.source.get(), this.max_file_kb.get(), this.description.get(),
            this.h_language.get(), Boolean.TRUE.equals(this.skip_index.get()));
//--jtl--execute--end--*
    }

//--jtl--helpers--begin--*
    /**
     * Shared body of add_source (also used by add_git_repo, ticket 2940): validates, then registers
     * (skipIndex) or indexes the source. Prints its own messages and sets exit code 1 on failure.
     *
     * @return true on success
     */
    public static boolean addSource(LynxIndexCLI cli, String dir, String source, Integer maxFileKb,
                                    String description, String hLanguage, boolean skipIndex) {
        ConsoleOutput console = cli.getConsole();
        String sourceName = source;
        String dirStr = dir;
        String descriptionVal = description;

        String descError = Projects.checkDescription(descriptionVal);
        if (descError != null) {
            console.printError(descError);
            cli.setExitCode(1);
            return false;
        }

        String hLanguageVal = hLanguage;
        String hError = SourceConfig.checkHLanguage(hLanguageVal);
        if (hError != null) {
            console.printError(hError);
            cli.setExitCode(1);
            return false;
        }

        if (sourceName == null || sourceName.isBlank()) {
            console.printError("--source is required: the name the new source is indexed under");
            cli.setExitCode(1);
            return false;
        }

        // Refuse an existing name rather than reconciling it. 'refresh' on an existing source is
        // the right command for that; silently accepting the name here would turn a typo into a
        // full re-walk of an unrelated corpus.
        try {
            if (Database.read(() -> new Projects(Database.getConnection()).findByName(sourceName)) != null) {
                console.printError("Source '" + sourceName + "' already exists — use '" + PN.refresh + " --source "
                    + sourceName + "' to update it, or '" + PN.remove_source + "' first to rebuild it");
                cli.setExitCode(1);
                return false;
            }
        } catch (SQLException e) {
            console.printError("Database error: " + e.getMessage());
            cli.setExitCode(1);
            return false;
        }

        if (dirStr == null || dirStr.isBlank() || !Files.isDirectory(Path.of(dirStr))) {
            console.printError("Not a directory: " + dirStr);
            cli.setExitCode(1);
            return false;
        }

        // Ticket 2320: register only. The row has no root node and no revision, so the first
        // refresh (or auto-refresh tick) sees an empty source and indexes everything.
        if (skipIndex) {
            Integer maxKb = maxFileKb;
            try {
                Projects projects = new Projects(Database.getConnection());
                SourceConfig sourceConfig = new SourceConfig(Database.getConnection());
                Database.writeChunk(() -> {
                    Projects.Entry p = projects.ensureProject(sourceName, Path.of(dirStr).toString());
                    sourceConfig.setHLanguage(p.id(), hLanguageVal);
                    if (maxKb != null) projects.setMaxFileKb(p.id(), maxKb);
                    if (descriptionVal != null && !descriptionVal.isBlank()) {
                        projects.setDescription(p.id(), descriptionVal);
                    }
                });
            } catch (SQLException e) {
                console.printError("Database error: " + e.getMessage());
                cli.setExitCode(1);
                return false;
            }
            console.printSuccess("Source '" + sourceName + "' registered; nothing was indexed (--skip_index). "
                + "Index it with: " + PN.refresh + " --source " + sourceName);
            return true;
        }

        // Same walk/chunk/Meili-sync as refresh — this command only adds the guard rails.
        RefreshResult result =
            RefreshCommand.refreshOneSource(cli, sourceName, dirStr, maxFileKb);
        if (!result.ok()) {
            cli.setExitCode(1);
            return false;
        }
        boolean hasDesc = descriptionVal != null && !descriptionVal.isBlank();
        boolean hasHLang = hLanguageVal != null && !hLanguageVal.isBlank();
        if (hasDesc || hasHLang) {
            try {
                Projects projects = new Projects(Database.getConnection());
                SourceConfig sourceConfig = new SourceConfig(Database.getConnection());
                Database.writeChunk(() -> {
                    Projects.Entry added = projects.findByName(sourceName);
                    if (added == null) return;
                    if (hasDesc) projects.setDescription(added.id(), descriptionVal);
                    if (hasHLang) sourceConfig.setHLanguage(added.id(), hLanguageVal);
                });
            } catch (SQLException e) {
                console.printError("Database error storing the description or h_language: " + e.getMessage());
                cli.setExitCode(1);
                return false;
            }
        }
        console.printSuccess("Source '" + sourceName + "' added (" + result.added()
            + " file(s) indexed). Update it later with: " + PN.refresh + " --source " + sourceName);
        return true;
    }

    /** Ticket 1975: runs refresh's chunked body; its own DB accesses are single units. */
    @Override
    public boolean isChunked() { return true; }

    /** Ticket 1973: refresh's cancellation points; a cancelled add leaves a partial source that 'refresh' completes. */
    @Override
    public boolean isCancellable() { return true; }
//--jtl--helpers--end--*

    // Internal name (the entity name; hidden alias, never listed), group and aliases (generated from
    // command(...) / group(...) / alias(...) in commands/groups/*.def)
    @Override
    public String getInternalName() {
        return "add_source";
    }

    @Override
    public String getGroup() {
        return "sources";
    }

    @Override
    public String getGroupTitle() {
        return "Sources";
    }

}
