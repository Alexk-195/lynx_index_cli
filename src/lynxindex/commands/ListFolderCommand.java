// @file_purpose Implementation of command for hotword "list_folder"
// @keywords explore structure nodes graph folder file navigate drill
// Partially generated from commands/groups/*.def and commands/commands.jtl.
// To change hotword/description/parameters: edit commands/groups/*.def and regenerate with: ./run.sh generate
// To change command behavior: edit ONLY the manual sections in this file, which are marked with "//--jtl--"

package lynxindex.commands;
import lynxindex.*;

//--jtl--imports--begin--*
import java.sql.SQLException;
//--jtl--imports--end--*

public class ListFolderCommand extends Command {

    // Argument declarations (generated) 
    private final StringArg path = new StringArg("path", false, null, "Project-prefixed path to explore (e.g. linux or linux/fs); omit to start at source root");
    private final StringArg source = new StringArg("source", false, null, "Project/source name (single string only); required when no path and no uid is given");
    private final StringArg uid = new StringArg("uid", false, null, "Alternative to path: UID (F-...) of a folder or file, or a plain number; a chunk UID (C-...) uses the chunk's file and says so in a Hint line first");
    private final IntegerArg depth = new IntegerArg("depth", false, 1, "Depth of subtree to show (default 1)");

    public ListFolderCommand() {
        super("list_folder", "Navigate the folder/file graph using project-prefixed paths (e.g. linux or linux/fs); omit path and pass --source to start at project root");
        args.setTextArgument(path);
        args.addFlag(source);
        args.addFlag(uid);
        args.addFlag(depth);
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
        String pathArg = this.path.get();
        String sourceArg = this.source.get();
        int depthVal = this.depth.get() != null ? this.depth.get() : 1;

        try {
            Projects projects = new Projects(Database.getConnection());
            Nodes nodes = new Nodes(Database.getConnection());
            Chunks chunks = new Chunks(Database.getConnection());

            Nodes.Entry rootNode;
            Projects.Entry project;

            String hint = null;
            boolean hasUid = this.uid.get() != null && !this.uid.get().isBlank();
            if (hasUid && pathArg != null && !pathArg.isEmpty()) {
                console.printError("Give either path or uid, not both.");
                return;
            }
            if (hasUid) {
                ReadTarget.Resolved target = ReadTarget.resolve(Database.getConnection(), null, this.uid.get(),
                    ReadTarget.Want.NODE);
                rootNode = target.node();
                hint = target.hint();
                project = target.project();
            } else if (pathArg == null || pathArg.isEmpty()) {
                // No path: require --source, start at project root
                if (sourceArg == null || sourceArg.isEmpty()) {
                    console.printError("--source is required when no path is given");
                    return;
                }
                project = projects.findByName(sourceArg);
                if (project == null) {
                    console.printError("Unknown source: " + sourceArg);
                    return;
                }
                if (project.rootNodeId() == null) {
                    console.printError("Project has no root node: " + sourceArg);
                    return;
                }
                rootNode = nodes.findById(project.rootNodeId());
                if (rootNode == null) {
                    console.printError("Root node missing for source: " + sourceArg);
                    return;
                }
            } else {
                // Path given: resolve node, infer source from path prefix if needed
                ReadTarget.Resolved target = ReadTarget.resolve(Database.getConnection(), pathArg, null,
                    ReadTarget.Want.NODE);
                rootNode = target.node();
                if (rootNode == null) {
                    console.printError("Unknown path: " + pathArg);
                    return;
                }
                project = target.project();
            }

            if (rootNode.typeId() != Nodes.TYPE_DIR) {
                // Ticket 3015: a file (or chunk) lists its parent folder; a root-level file lists the project root.
                Long parentId = rootNode.parentId() != null ? rootNode.parentId() : project.rootNodeId();
                Nodes.Entry parent = parentId == null ? null : nodes.findById(parentId);
                if (parent != null && parent.id() != rootNode.id()) {
                    String fileUid = Uid.format(Uid.Kind.FILE, rootNode.id());
                    String parentUid = Uid.format(Uid.Kind.FILE, parent.id());
                    if (hint != null) {
                        String chunkUid = Uid.format(Uid.Kind.CHUNK, Uid.parse(Uid.Kind.CHUNK, this.uid.get()).id());
                        hint = "Hint: " + chunkUid + " is a chunk of file " + fileUid + "; showing its folder " + parentUid
                            + ". Use " + PN.read_file_lines + "(uid=" + chunkUid + ") to read the chunk.";
                    } else {
                        hint = "Hint: " + fileUid + " is a file; showing its folder " + parentUid
                            + ". Use " + PN.read_file_lines + "(uid=" + fileUid + ") to read it.";
                    }
                    rootNode = parent;
                }
            }
            if (hint != null) console.println(hint);
            FolderListing.printHeader(console, rootNode, project);
            FolderListing.printChildren(console, nodes, chunks, rootNode, depthVal, 0);

        } catch (IllegalArgumentException e) {
            console.printError(e.getMessage());
        } catch (SQLException e) {
            console.printError("Database error: " + e.getMessage());
        }
//--jtl--execute--end--*
    }

//--jtl--helpers--begin--*
//--jtl--helpers--end--*

    // Internal name (the entity name; hidden alias, never listed), group and aliases (generated from
    // command(...) / group(...) / alias(...) in commands/groups/*.def)
    @Override
    public String getInternalName() {
        return "list_folder";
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
