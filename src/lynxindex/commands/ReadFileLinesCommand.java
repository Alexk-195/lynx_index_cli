// @file_purpose Implementation of command for hotword "read_file_lines"
// @keywords read lines file chunk range context drill-down search hit whole file numbered line numbers UID
// Partially generated from commands/groups/*.def and commands/commands.jtl.
// To change hotword/description/parameters: edit commands/groups/*.def and regenerate with: ./run.sh generate
// To change command behavior: edit ONLY the manual sections in this file, which are marked with "//--jtl--"

package lynxindex.commands;
import lynxindex.*;

//--jtl--imports--begin--*
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
//--jtl--imports--end--*

public class ReadFileLinesCommand extends Command {

    // Argument declarations (generated) 
    private final StringArg path = new StringArg("path", false, null, "Project-prefixed file path (e.g. linux/fs/open.c); a prefixed UID (F-..., C-...) given here is used as uid. Give path or uid, not both");
    private final StringArg uid = new StringArg("uid", false, null, "File or folder UID (F-...) or chunk UID (C-..., from search); the prefix is required, a plain number is rejected. Give path or uid, not both");
    private final IntegerArg start_line = new IntegerArg("start_line", false, null, "First line (1-based, inclusive, >= 1); without end_line: 21 lines from here");
    private final IntegerArg end_line = new IntegerArg("end_line", false, null, "Last line (1-based, inclusive, >= start_line, clamped to the file length); without start_line: the 21 lines ending here");
    private final IntegerArg max_lines = new IntegerArg("max_lines", false, 500, "Maximum number of lines printed on every route (default 500; 0 = no limit)");
    private final IntegerArg context_lines = new IntegerArg("context_lines", false, null, "Lines added above and below the chunk or the explicit range (default 10 around a chunk without range, else 0; ignored for the whole file)");
    private final BooleanArg print_line_numbers = new BooleanArg("print_line_numbers", false, true, "Prefix every line with its 1-based line number, e.g. '120: text' (default true; pass false for raw text)");

    public ReadFileLinesCommand() {
        super("read_file_lines", "Read numbered lines of an indexed file by project-prefixed path or UID: a chunk UID (C-..., from search) gives the hit plus context_lines, a file UID or path gives the whole file (capped at max_lines) or the range start_line/end_line; a folder shows its listing");
        args.setTextArgument(path);
        args.addFlag(uid);
        args.addFlag(start_line);
        args.addFlag(end_line);
        args.addFlag(max_lines);
        args.addFlag(context_lines);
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
        ConsoleOutput console = cli.getConsole();
        Integer startArg = this.start_line.get();
        Integer endArg = this.end_line.get();
        int maxLines = this.max_lines.get() != null ? this.max_lines.get() : 500;
        Integer contextArg = this.context_lines.get();
        boolean numbered = !Boolean.FALSE.equals(this.print_line_numbers.get());

        if (maxLines < 0) {
            console.printError("max_lines must be 0 (no limit) or more");
            return;
        }
        if (contextArg != null && contextArg < 0) {
            console.printError("context_lines must be 0 or more");
            return;
        }
        if (startArg != null && startArg < 1) {
            console.printError("start_line must be >= 1");
            return;
        }
        if (endArg != null && endArg < 1) {
            console.printError("end_line must be >= 1");
            return;
        }
        if (startArg != null && endArg != null && startArg > endArg) {
            console.printError("end_line must be >= start_line");
            return;
        }

        try {
            Connection conn = Database.getConnection();
            String pathArg = blankToNull(this.path.get());
            String uidArg = blankToNull(this.uid.get());
            String argErr = UidResolver.pathOrUidError(pathArg, uidArg);
            if (argErr != null) {
                console.printError(argErr);
                return;
            }
            if (pathArg != null) {
                // a prefixed UID in path is the uid; a project path that merely looks like one stays a path
                if (isDigitsOnly(pathArg)) Uid.parseAny(pathArg);
                if (pathArg.indexOf('/') < 0 && looksLikeUid(pathArg)) {
                    uidArg = pathArg;
                    pathArg = null;
                }
            }

            ReadTarget.Resolved target;
            Chunks.Entry chunk = null;
            String hint = null;
            if (uidArg != null) {
                Uid.Parsed parsed = Uid.parseAny(uidArg);
                target = ReadTarget.resolve(conn, null, uidArg,
                    parsed.kind() == Uid.Kind.CHUNK ? ReadTarget.Want.CHUNK : ReadTarget.Want.NODE);
                chunk = target.chunk();
            } else {
                target = ReadTarget.resolve(conn, pathArg, null, ReadTarget.Want.NODE);
                if (target.node() == null) {
                    console.printError("Unknown path: " + pathArg);
                    return;
                }
            }
            Nodes.Entry node = target.node();
            String fileUid = Uid.format(Uid.Kind.FILE, node.id());

            if (node.typeId() == Nodes.TYPE_DIR) {
                console.println("Hint: " + fileUid + " is a folder; showing its entries. Use " + PN.read_file_lines + "(uid=...) with a file UID below, or " + PN.list_folder + "(uid="
                    + fileUid + ", depth=2).");
                FolderListing.printHeader(console, node, target.project());
                FolderListing.printChildren(console, new Nodes(conn), new Chunks(conn), node, 1, 0);
                return;
            }
            if (node.stateId() == Nodes.STATE_SKIPPED) {
                console.printError(ReadTarget.skippedError(new Nodes(conn), node).getMessage());
                return;
            }

            Path disk = target.diskPath();
            int total = FileLines.head(disk, 1).total();
            boolean explicitRange = startArg != null || endArg != null;
            if (startArg != null && startArg > total) {
                console.printError("start_line " + startArg + " exceeds file length (" + total + " lines)");
                return;
            }
            if (chunk != null && chunk.startLine() > total) {
                console.printError(Uid.format(Uid.Kind.CHUNK, chunk.id()) + " lines " + chunk.startLine() + "-"
                    + chunk.endLine() + " are past the end of " + node.path() + " (" + total
                    + " lines on disk): the file changed since indexing; search again");
                return;
            }

            // the range of the row, before context, clamping and the max_lines cap
            int from;
            int to;
            if (startArg != null) {
                from = startArg;
                to = endArg != null ? endArg : startArg + 20;
            } else if (endArg != null) {
                int e = Math.min(endArg, Math.max(total, 1));
                from = Math.max(1, e - 20);
                to = e;
            } else if (chunk != null) {
                from = chunk.startLine();
                to = chunk.endLine();
            } else {
                from = 1;
                to = total;
            }
            boolean wholeFile = !explicitRange && chunk == null;
            int context = wholeFile ? 0 : contextArg != null ? contextArg : (chunk != null && !explicitRange ? 10 : 0);
            from = Math.max(1, from - context);
            to = Math.min(total, to + context);

            FileLines.Slice slice;
            boolean truncated = false;
            if (total == 0) {
                slice = new FileLines.Slice(0, 0, 0, java.util.List.of());
            } else {
                int shownTo = to;
                if (maxLines > 0 && to - from + 1 > maxLines) {
                    shownTo = from + maxLines - 1;
                    truncated = true;
                }
                slice = FileLines.range(disk, from, shownTo);
            }

            String uidLine = chunk != null && !explicitRange
                ? Uid.format(Uid.Kind.CHUNK, chunk.id()) + " (file " + fileUid + ")" : fileUid;
            if (chunk != null && explicitRange) {
                console.println("Hint: " + Uid.format(Uid.Kind.CHUNK, chunk.id()) + " is a chunk of " + fileUid
                    + "; showing the requested lines " + slice.from() + "-" + slice.to()
                    + ". Omit start_line/end_line to get the chunk with context.");
            }
            FileLines.printHeader(console, node.path(), uidLine, slice, true, truncated);
            FileLines.printLines(console, slice, numbered);
            if (truncated) {
                console.println();
                console.println(FileLines.truncationFooter(slice, fileUid));
            }
        } catch (FileLines.ReadError e) {
            console.printError(e.getMessage());
        } catch (IllegalArgumentException e) {
            console.printError(e.getMessage());
        } catch (SQLException e) {
            console.printError("Database error: " + e.getMessage());
        }
//--jtl--execute--end--*
    }

//--jtl--helpers--begin--*
    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    private static boolean isDigitsOnly(String s) {
        return s.chars().allMatch(c -> c >= '0' && c <= '9');
    }

    /** True when the text parses as a prefixed UID (F- or C-). */
    private static boolean looksLikeUid(String s) {
        try {
            Uid.parseAny(s);
            return true;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }
//--jtl--helpers--end--*

    // Internal name (the entity name; hidden alias, never listed), group and aliases (generated from
    // command(...) / group(...) / alias(...) in commands/groups/*.def)
    @Override
    public String getInternalName() {
        return "read_file_lines";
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
