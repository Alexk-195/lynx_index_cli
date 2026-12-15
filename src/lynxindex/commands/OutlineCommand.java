// @file_purpose Implementation of command for hotword "outline"
// @keywords outline structure table of contents tree elements class method field heading file overview Tree-sitter
// Partially generated from commands/groups/*.def and commands/commands.jtl.
// To change hotword/description/parameters: edit commands/groups/*.def and regenerate with: ./run.sh generate
// To change command behavior: edit ONLY the manual sections in this file, which are marked with "//--jtl--"

package lynxindex.commands;
import lynxindex.*;

//--jtl--imports--begin--*
import java.sql.Connection;
import java.sql.SQLException;
//--jtl--imports--end--*

public class OutlineCommand extends Command {

    // Argument declarations (generated) 
    private final StringArg path = new StringArg("path", false, null, "Project-prefixed node path (e.g. lynx/lynxindex/HitElements.java) — use paths from search or search_by_filename; give path or uid");
    private final StringArg uid = new StringArg("uid", false, null, "Alternative to path: file UID (F-..., as printed by search_by_filename, list_folder or read_file_lines) or a plain file number; a chunk UID (C-...) from search reads its file and says so in a Hint line first. Give path or uid");
    private final IntegerArg depth = new IntegerArg("depth", false, null, "Maximum depth shown (0 = only the top level; default: all levels)");
    private final StringArg kind = new StringArg("kind", false, null, "Only these kinds: codes (mth,fn) or the words type (cls ifc st enm), callable (mth fn ctor), field (fld prp ev); a hidden parent is replaced by its children");
    private final BooleanArg doc = new BooleanArg("doc", false, false, "Append the first line of each element's doc comment (at most 80 characters)");
    private final IntegerArg limit = new IntegerArg("limit", false, 300, "Maximum number of lines (default 300, max 1000)");

    public OutlineCommand() {
        super("read_outline", "Show the structural table of contents of one indexed file (classes, methods, fields, headings) as an indented tree with line ranges, from the Tree-sitter elements; a cheap look at a file before read_file_lines");
        args.setTextArgument(path);
        args.addFlag(uid);
        args.addFlag(depth);
        args.addFlag(kind);
        args.addFlag(doc);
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
        // Read lane: the read gate is held, so the second (read-only) connection sees every committed row.
        ConsoleOutput console = cli.getConsole();
        try (Connection conn = ReadOnlySql.openReadOnly(Database.getPath())) {
            ReadTarget.Resolved target = ReadTarget.resolve(conn, path.get(), uid.get(), ReadTarget.Want.NODE);
            if (target.node() != null && target.node().typeId() == Nodes.TYPE_DIR) {
                // Ticket 3015 (Q2): a folder shows its listing, depth 1, after a Hint line.
                String folderUid = Uid.format(Uid.Kind.FILE, target.node().id());
                console.println("Hint: " + folderUid + " is a folder; showing its entries. Use " + PN.outline + "(uid=...) with a file UID below, or " + PN.list_folder + "(uid="
                    + folderUid + ", depth=2).");
                FolderListing.printHeader(console, target.node(), target.project());
                FolderListing.printChildren(console, new Nodes(conn), new Chunks(conn), target.node(), 1, 0);
                return;
            }
            String filePath = path.get();
            if (target.node() != null && uid.get() != null && !uid.get().isBlank()) {
                filePath = target.node().path();
                if (target.hint() != null) console.println(target.hint());
            }
            console.println(ElementQueries.outline(conn, filePath, depth.get(), kind.get(),
                Boolean.TRUE.equals(doc.get()), limit.get(), ReadOnlySql.elementTimeoutMs()));
        } catch (IllegalArgumentException | ElementQueries.BadRequest e) {
            console.printError(e.getMessage());
        } catch (SQLException e) {
            console.printError("SQL error: " + e.getMessage());
        }
//--jtl--execute--end--*
    }

//--jtl--helpers--begin--*
//--jtl--helpers--end--*

    // Internal name (the entity name; hidden alias, never listed), group and aliases (generated from
    // command(...) / group(...) / alias(...) in commands/groups/*.def)
    @Override
    public String getInternalName() {
        return "outline";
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
