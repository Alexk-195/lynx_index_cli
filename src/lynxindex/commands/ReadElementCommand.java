// @file_purpose Implementation of command for hotword "read_element"
// @keywords read element source body definition doc comment function method class search_by_element read_file_lines
// Partially generated from commands/groups/*.def and commands/commands.jtl.
// To change hotword/description/parameters: edit commands/groups/*.def and regenerate with: ./run.sh generate
// To change command behavior: edit ONLY the manual sections in this file, which are marked with "//--jtl--"

package lynxindex.commands;
import lynxindex.*;

//--jtl--imports--begin--*
import java.sql.Connection;
import java.sql.SQLException;
//--jtl--imports--end--*

public class ReadElementCommand extends Command {

    // Argument declarations (generated) 
    private final StringArg name = new StringArg("name", true, null, "Simple name (sqlFor), partially qualified (HitElements.sqlFor) or qualified name; . and :: are equivalent; case-sensitive; * is a wildcard; a name with parentheses (sqlFor(int)) matches that exact signature, otherwise all overloads match");
    private final StringArg path = new StringArg("path", false, null, "Only elements of this exact project-prefixed file path (e.g. lynx/lynxindex/HitElements.java); use it when several elements match");
    private final StringArg uid = new StringArg("uid", false, null, "Alternative to path: restrict to the file with this UID (F-...) or plain file number; a chunk UID (C-...) uses the chunk's file and says so in a Hint line first; a folder is an error");
    private final StringArg kind = new StringArg("kind", false, null, "Element kinds: codes (mth,fn) or the words type (cls ifc st enm), callable (mth fn ctor), field (fld prp ev); default every kind except ns (namespace only with kind=ns)");
    private final StringArg source = new StringArg("source", false, null, "Filter by source/project name — single string \"linux\", comma-separated \"linux,myrepo\", or JSON array [\"linux\",\"myrepo\"]; unknown names are an error");
    private final IntegerArg max_lines = new IntegerArg("max_lines", false, 150, "Maximum number of lines (default 150, max 1000); a longer element is cut with a footer");
    private final BooleanArg print_line_numbers = new BooleanArg("print_line_numbers", false, true, "Prefix every line with its 1-based line number (default true); false prints the raw lines");

    public ReadElementCommand() {
        super("read_element", "Resolve one element (class, function, method, field) by simple, partially qualified or qualified name like search_by_element and return its source text including the doc comment, with line numbers, in one call");
        args.setTextArgument(name);
        args.addFlag(path);
        args.addFlag(uid);
        args.addFlag(kind);
        args.addFlag(source);
        args.addFlag(max_lines);
        args.addFlag(print_line_numbers);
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
        try {
            String srcErr = Projects.checkSources(source.get());
            if (srcErr != null) { console.printError(srcErr); return; }
            String uidName = prefixedUidKind(name.get());
            if (uidName != null) {
                String n = name.get().strip();
                console.printError(uidName.equals("C")
                    ? n + " is a chunk UID, not an element name: use " + PN.read_file_lines + "(uid=" + n + "), or " + PN.outline + "(uid=" + n + ") to see its file's elements"
                    : n + " is a file UID, not an element name: use " + PN.outline + "(uid=" + n + ") or " + PN.read_file_lines + "(uid=" + n + ")");
                return;
            }
            try (Connection conn = ReadOnlySql.openReadOnly(Database.getPath())) {
                String filePath = path.get();
                boolean hasUid = uid.get() != null && !uid.get().isBlank();
                if (hasUid || (filePath != null && !filePath.isBlank())) {
                    ReadTarget.Resolved target = ReadTarget.resolve(conn,
                        filePath == null || filePath.isBlank() ? null : filePath.strip(), uid.get(), ReadTarget.Want.NODE);
                    if (target.node() != null && target.node().typeId() == Nodes.TYPE_DIR) {
                        console.printError(Uid.format(Uid.Kind.FILE, target.node().id()) + " is a folder (" + target.node().path()
                            + "): " + PN.read_element + " needs a file in path or uid; use source=... or " + PN.find_element);
                        return;
                    }
                    if (hasUid) {
                        filePath = target.node().path();
                        if (target.hint() != null) console.println(target.hint());
                    }
                }
                console.println(ElementQueries.readElement(conn, name.get(), filePath, kind.get(),
                    SearchCommand.parseSources(source.get()), max_lines.get(),
                    !Boolean.FALSE.equals(print_line_numbers.get()), ReadOnlySql.elementTimeoutMs()));
            }
        } catch (IllegalArgumentException | ElementQueries.BadRequest e) {
            console.printError(e.getMessage());
        } catch (SQLException e) {
            console.printError("SQL error: " + e.getMessage());
        }
//--jtl--execute--end--*
    }

//--jtl--helpers--begin--*
    /** "F" or "C" when {@code text} is a valid prefixed UID (check character ok), else null; plain numbers and names are null. */
    static String prefixedUidKind(String text) {
        if (text == null) return null;
        String t = text.strip();
        if (t.length() < 3 || t.indexOf('-') != 1) return null;
        try {
            Uid.Parsed p = Uid.parse(Uid.Kind.FILE, t);
            return p.plain() ? null : String.valueOf(p.kind().prefix);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
//--jtl--helpers--end--*

    // Internal name (the entity name; hidden alias, never listed), group and aliases (generated from
    // command(...) / group(...) / alias(...) in commands/groups/*.def)
    @Override
    public String getInternalName() {
        return "read_element";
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
