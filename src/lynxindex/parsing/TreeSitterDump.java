// @file_purpose Helper that parses one Java file and prints all named nodes with type, start line and end line.
// @keywords TreeSitterDump dump named nodes indented outline Tree-sitter smoke test
package lynxindex.parsing;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** Debug helper: prints the named-node tree of a Java file, one node per line. */
public final class TreeSitterDump {
    private TreeSitterDump() {
    }

    /**
     * Parses the file with the Java grammar and renders every named node as
     * {@code <indent>type start-end} (1-based inclusive lines).
     */
    public static String dump(Path javaFile) throws IOException {
        byte[] bytes = Files.readAllBytes(javaFile);
        try (TsParser parser = TsParser.forJava(); TsTree tree = parser.parse(bytes)) {
            StringBuilder sb = new StringBuilder();
            append(sb, tree.root(), 0);
            return sb.toString();
        }
    }

    private static void append(StringBuilder sb, TsNode n, int depth) {
        sb.append("  ".repeat(depth)).append(n.type()).append(' ')
                .append(n.startLine()).append('-').append(n.endLine()).append('\n');
        for (TsNode c : n.namedChildren()) {
            append(sb, c, depth + 1);
        }
    }

    /** Usage: TreeSitterDump File.java (optional -Dlynx.treesitter.dir). */
    public static void main(String[] args) throws IOException {
        System.out.print(dump(Path.of(args[0])));
    }
}
