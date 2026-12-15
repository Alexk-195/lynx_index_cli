// @file_purpose Gated DB transaction wrapper and directory-chain node creation shared by refresh and index_file
// @keywords gatedTransaction ensureDirChain dirCache withGate checkpoint transaction nodes directory parent chain

package lynxindex.refresh;

import java.sql.SQLException;
import java.util.Map;

import lynxindex.BackgroundTaskRunner;
import lynxindex.Database;
import lynxindex.Nodes;

public final class RefreshDb {
    private RefreshDb() {}

    /**
     * Runs one file's reconcile transaction, or one pruned node's delete transaction, as a
     * single write chunk (ticket #1591/#1593, #1975): acquire the write side, run the
     * transaction, release the gate, then call {@code checkpoint} — which parks on pause and
     * throws on interrupt for background callers, and is a no-op for foreground ones. Keeps
     * {@link Database#inTransaction} itself unchanged; this only wraps it with the gate.
     */
    public static void gatedTransaction(Runnable checkpoint, Database.TxVoid action) throws SQLException {
        try {
            BackgroundTaskRunner.withGate(checkpoint, () -> Database.inTransaction(action));
        } catch (SQLException e) {
            throw e;
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            // withGate's Unit<T> declares "throws Exception" for generality, but the only
            // checked exception this particular unit (Database.inTransaction) can throw is
            // SQLException, already re-thrown above; anything else here is unexpected.
            throw new SQLException("Unexpected error during gated transaction", e);
        }
    }

    /**
     * Runs one read-only unit under the shared read side of the gate (it runs alongside MCP
     * reads), then calls {@code checkpoint} with the gate released.
     */
    public static <T> T gatedRead(Runnable checkpoint, Database.TxAction<T> action) throws SQLException {
        T result = Database.read(action);
        checkpoint.run();
        return result;
    }

    /**
     * Runs one short write unit as a write chunk (one transaction under the exclusive write
     * side), then calls {@code checkpoint} with the gate released.
     */
    public static <T> T gatedWrite(Runnable checkpoint, Database.TxAction<T> action) throws SQLException {
        T result = Database.writeChunk(action);
        checkpoint.run();
        return result;
    }

    /**
     * Ensures all intermediate dir nodes exist for a file node path like "source/a/b/c.c".
     * The root node ("source") must already exist. Creates "source/a" and "source/a/b" as
     * TYPE_DIR nodes with the correct parent chain, then returns the immediate parent id.
     * Uses dirCache (path→id) to avoid redundant SQL within a single refresh run.
     * Dir nodes are left in place even if the last file under them is later removed.
     */
    public static long ensureDirChain(Nodes nodes, long projectId, long rootNodeId,
                                      String nodePath, Map<String, Long> dirCache)
            throws SQLException {
        String[] parts = nodePath.split("/");
        // parts[0] = source root (already exists as rootNodeId)
        // parts[1..len-2] = intermediate dirs to create
        // parts[len-1] = the file itself
        if (parts.length <= 2) return rootNodeId;

        long parentId = rootNodeId;
        StringBuilder sb = new StringBuilder(parts[0]);
        for (int i = 1; i < parts.length - 1; i++) {
            sb.append('/').append(parts[i]);
            String dirPath = sb.toString();
            Long cached = dirCache.get(dirPath);
            if (cached != null) {
                parentId = cached;
            } else {
                Nodes.UpsertResult res = nodes.addOrUpdate(projectId, parentId, Nodes.TYPE_DIR, dirPath, null, null);
                if (res.status() == Nodes.UpsertStatus.INSERTED) {
                    nodes.setState(res.entry().id(), Nodes.STATE_INDEXED);
                }
                parentId = res.entry().id();
                dirCache.put(dirPath, parentId);
            }
        }
        return parentId;
    }
}
