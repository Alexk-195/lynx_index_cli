// @file_purpose Implementation of command for hotword "change_source"
// @keywords change source rename path max_file_kb description project edit
// Partially generated from commands/groups/*.def and commands/commands.jtl.
// To change hotword/description/parameters: edit commands/groups/*.def and regenerate with: ./run.sh generate
// To change command behavior: edit ONLY the manual sections in this file, which are marked with "//--jtl--"

package lynxindex.commands;
import lynxindex.*;

//--jtl--imports--begin--*
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
//--jtl--imports--end--*

public class ChangeSourceCommand extends Command {

    // Argument declarations (generated) 
    private final StringArg source = new StringArg("source", true, null, "Current name of the source/project to change");
    private final StringArg name = new StringArg("name", false, null, "New name for the source/project (must not already exist, no '/')");
    private final StringArg path = new StringArg("path", false, null, "New filesystem root directory of the source (must exist); run refresh afterwards");
    private final IntegerArg max_file_kb = new IntegerArg("max_file_kb", false, null, "New stored size limit in KB for the source (0 = no limit)");
    private final StringArg description = new StringArg("description", false, null, "New description of the source (max 300 characters; empty text clears it)");
    private final StringArg h_language = new StringArg("h_language", false, null, "Language of the source's .h files: c or cpp (empty value clears it, which means c)");

    public ChangeSourceCommand() {
        super("source_set", "Change a source's name, root path, max file size, description or .h language, keeping derived data consistent");
        args.setTextArgument(source);
        args.addFlag(name);
        args.addFlag(path);
        args.addFlag(max_file_kb);
        args.addFlag(description);
        args.addFlag(h_language);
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
        String oldName = this.source.get();
        String newName = this.name.get();
        String newPathArg = this.path.get();
        Integer newMaxKb = this.max_file_kb.get();
        String newDescArg = this.description.get();
        String newHArg = this.h_language.get();

        if (newName == null && newPathArg == null && newMaxKb == null && newDescArg == null && newHArg == null) {
            console.printError("Nothing to change: give at least one of --name, --path, --max_file_kb, --description, --h_language");
            return;
        }
        String hError = SourceConfig.checkHLanguage(newHArg);
        if (hError != null) { console.printError(hError); return; }
        // Empty/blank value clears h_language (stored as no row, meaning c).
        String newH = newHArg == null || newHArg.isBlank() ? null : newHArg.strip();
        String descError = Projects.checkDescription(newDescArg);
        if (descError != null) { console.printError(descError); return; }
        // Empty/blank text clears the description (stored as NULL).
        String newDesc = newDescArg == null || newDescArg.isBlank() ? null : newDescArg.strip();
        if (newName != null) {
            if (newName.isBlank()) { console.printError("--name must not be empty"); return; }
            if (newName.contains("/")) { console.printError("Source name must not contain '/'"); return; }
        }
        if (newMaxKb != null && newMaxKb < 0) {
            console.printError("--max_file_kb must be >= 0 (0 = no limit)");
            return;
        }
        String newPath = null;
        if (newPathArg != null) {
            Path p = Path.of(newPathArg).toAbsolutePath().normalize();
            if (!Files.isDirectory(p)) {
                console.printError("--path is not an existing directory: " + p);
                return;
            }
            newPath = p.toString();
        }

        Connection conn = Database.getConnection();
        Projects projects = new Projects(conn);

        try {
            Projects.Entry project = projects.findByName(oldName);
            if (project == null) {
                console.printError("Source '" + oldName + "' not found. See " + PN.list_sources + ".");
                return;
            }
            boolean rename = newName != null && !newName.equals(oldName);
            if (rename && projects.findByName(newName) != null) {
                console.printError("A source named '" + newName + "' already exists.");
                return;
            }
            boolean repath = newPath != null && !newPath.equals(project.path());
            Integer oldMaxKb = projects.findMaxFileKb(oldName);
            boolean remax = newMaxKb != null && !newMaxKb.equals(oldMaxKb);
            String oldDesc = projects.findDescription(oldName);
            boolean redesc = newDescArg != null && !java.util.Objects.equals(newDesc, oldDesc);
            SourceConfig sourceConfig = new SourceConfig(conn);
            String oldH = sourceConfig.getHLanguage(project.id());
            boolean reh = newHArg != null && !java.util.Objects.equals(newH, oldH);
            if (!rename && !repath && !remax && !redesc && !reh) {
                console.printError("Nothing to change: the given values equal the current ones.");
                return;
            }

            final String targetPath = newPath;
            Database.inTransaction(() -> {
                long id = project.id();
                if (rename) renameSource(conn, projects, id, oldName, newName);
                if (repath) {
                    projects.updatePath(id, targetPath);
                    projects.updateSourceRevision(id, null);
                    new AutoRefresh(conn).clearLastRevisionBySource(id);
                }
                if (remax) projects.setMaxFileKb(id, newMaxKb);
                if (redesc) projects.setDescription(id, newDesc);
                if (reh) sourceConfig.setHLanguage(id, newH);
                return null;
            });

            String current = rename ? newName : oldName;
            List<String> lines = new ArrayList<>();
            if (rename) lines.add("name: " + oldName + " -> " + newName);
            if (repath) lines.add("path: " + project.path() + " -> " + newPath);
            if (remax) lines.add("max_file_kb: " + (oldMaxKb == null ? "(unset)" : oldMaxKb) + " -> " + newMaxKb);
            if (redesc) lines.add("description: " + (oldDesc == null ? "(none)" : "\"" + oldDesc + "\"")
                + " -> " + (newDesc == null ? "(none)" : "\"" + newDesc + "\""));
            if (reh) lines.add("h_language: " + (oldH == null ? "(unset, c)" : oldH)
                + " -> " + (newH == null ? "(unset, c)" : newH));
            console.printSuccess("Changed source '" + oldName + "': " + String.join("; ", lines));
            // This command only edits SQLite: it never refreshes or reindexes. Tell the operator
            // what is still required, or that the auto-refresh schedule will take care of it.
            boolean autoRefreshed = false;
            for (AutoRefresh.Entry row : new AutoRefresh(conn).listBySource(project.id())) {
                if (row.enabled()) autoRefreshed = true;
            }
            if (rename || repath) {
                console.printWarning("Nothing was refreshed or reindexed. Required next:");
                if (repath) {
                    console.printInfo("  " + PN.refresh + " --source " + current + "      (re-sync content from the new path)");
                }
                if (rename) {
                    console.printInfo("  " + PN.reindex + " --source " + current + "      (push the renamed source to Meilisearch)");
                    console.printInfo("  " + PN.reindex + " --source " + oldName + "      (drop its old documents from Meilisearch)");
                }
                console.printInfo(autoRefreshed
                    ? "  This source has an enabled auto-refresh schedule: the content refresh will run automatically on the next due tick (see " + PN.auto_refresh_list + "); a rename's " + PN.reindex + " is still manual."
                    : "  No enabled auto-refresh schedule for this source: run the commands above by hand.");
            }
        } catch (SQLException e) {
            console.printError("Database error: " + e.getMessage());
        }
//--jtl--execute--end--*
    }

//--jtl--helpers--begin--*
    /** projects.name, node paths, nodes_fts of one source, inside the caller's transaction. */
    private static void renameSource(Connection conn, Projects projects, long id, String oldName, String newName)
            throws SQLException {
        Nodes nodes = new Nodes(conn);
        NodesFts nodesFts = new NodesFts(conn);
        projects.rename(id, newName);
        nodes.updatePathPrefix(id, oldName, newName);
        nodesFts.deleteByProject(id);
        for (Nodes.Entry f : nodes.listFilesByProject(id)) {
            nodesFts.upsert(f.id(), Path.of(f.path()).getFileName().toString(), f.path());
        }
    }

//--jtl--helpers--end--*

    // Internal name (the entity name; hidden alias, never listed), group and aliases (generated from
    // command(...) / group(...) / alias(...) in commands/groups/*.def)
    @Override
    public String getInternalName() {
        return "change_source";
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
