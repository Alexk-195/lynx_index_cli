// @file_purpose Lazy iterator over the file nodes of selected sources (streaming SQL cursor, path order) plus source-name resolution used by grep.
// @keywords NodeItemIterator resolveTargets resolveDiskPath streaming node cursor FilePathCursor source list unknown source used by grep tickets 1880 1890 ticket 3021 listAll
package lynxindex;

import java.nio.file.Path;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.NoSuchElementException;

/**
 * Lazily walks the file nodes of all target projects (path order within each project) through a
 * streaming SQL cursor, so no full node list is held in memory. A SQL failure ends the iteration
 * and is kept in {@link #failure}. Extracted from GrepCommand (ticket 1870) in ticket 1880.
 */
public final class NodeItemIterator implements java.util.Iterator<GrepScanner.Item>, AutoCloseable {
    private final Nodes nodes;
    private final List<Projects.Entry> targets;
    private int nextTarget = 0;
    private Projects.Entry current;
    private Nodes.FilePathCursor cursor;
    private GrepScanner.Item pending;
    /** First SQL failure met while iterating, or null. */
    public SQLException failure;
    /** Nanoseconds spent inside the cursor (SQL stepping) and building items; for profiling. */
    public long listingNanos;
    /** Number of items handed out so far. */
    public long listed;

    /** Normalised (leading dot, lower case) extension filter, or null for no filter. */
    private final String extFilter;

    public NodeItemIterator(Nodes nodes, List<Projects.Entry> targets) {
        this(nodes, targets, null);
    }

    /**
     * @param ext extension filter as given to {@code search} ({@code .c} or {@code c}; blank = none). Files of other
     *            extensions are skipped while listing, before any file is opened (ticket 2960).
     */
    public NodeItemIterator(Nodes nodes, List<Projects.Entry> targets, String ext) {
        this.nodes = nodes;
        this.targets = targets;
        this.extFilter = normalizeExt(ext);
    }

    /** The extension filter as the iterator compares it ({@link #fileExt} form: leading dot, lower case); null for no filter. */
    public static String normalizeExt(String ext) {
        return ext == null || ext.isBlank() ? null : SearchFilters.normalizeExt(ext.trim()).toLowerCase(java.util.Locale.ROOT);
    }

    /**
     * Extension of a node path by the {@code v_files.ext} rule, with the leading dot and in lower case
     * ({@code .c}); null for dot-less names and dot-files (name whose first dot is its first character).
     */
    public static String fileExt(String nodePath) {
        String name = nodePath.substring(nodePath.lastIndexOf('/') + 1);
        if (name.indexOf('.') <= 0) return null;
        return name.substring(name.lastIndexOf('.')).toLowerCase(java.util.Locale.ROOT);
    }

    /** On-disk location of a project-prefixed node path. */
    public static Path resolveDiskPath(Projects.Entry project, String nodePath) {
        String relative = nodePath.substring(project.name().length() + 1);
        return Path.of(project.path()).resolve(relative);
    }

    /**
     * Resolves the requested source names (empty = all sources) to projects; unknown names are
     * reported through {@code console} as warnings and skipped.
     */
    public static List<Projects.Entry> resolveTargets(Projects projects, List<String> requested,
                                                      ConsoleOutput console) throws SQLException {
        List<Projects.Entry> targets = new ArrayList<>();
        if (requested.isEmpty()) {
            targets.addAll(projects.listAll()); // Ticket 3021: no chunk counts, grep needs only name and path
        } else {
            for (String name : requested) {
                Projects.Entry p = projects.findByName(name);
                if (p == null) console.printWarning("Unknown source: " + name);
                else targets.add(p);
            }
        }
        return targets;
    }

    @Override
    public boolean hasNext() {
        if (pending != null) return true;
        long t0 = System.nanoTime();
        try {
            while (true) {
                if (cursor == null) {
                    if (nextTarget >= targets.size()) return false;
                    current = targets.get(nextTarget++);
                    cursor = nodes.openFilePathCursor(current.id());
                }
                if (cursor.next()) {
                    String path = cursor.path();
                    if (extFilter != null && !extFilter.equals(fileExt(path))) continue;
                    pending = new GrepScanner.Item(path, resolveDiskPath(current, path));
                    return true;
                }
                cursor.close();
                cursor = null;
            }
        } catch (SQLException e) {
            failure = e;
            return false;
        } finally {
            listingNanos += System.nanoTime() - t0;
        }
    }

    @Override
    public GrepScanner.Item next() {
        if (!hasNext()) throw new NoSuchElementException();
        GrepScanner.Item item = pending;
        pending = null;
        listed++;
        return item;
    }

    @Override
    public void close() throws SQLException {
        if (cursor != null) { cursor.close(); cursor = null; }
    }
}
