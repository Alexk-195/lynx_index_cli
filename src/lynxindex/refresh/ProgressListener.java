// @file_purpose Callback interface receiving structured progress of a refresh run
// @keywords ProgressListener progress phase done total unit auto-refresh callback

package lynxindex.refresh;

/**
 * Receives structured progress of a run — {@code phase} (e.g. "reconciling"), {@code done}
 * and {@code total} in {@code unit}s; {@code total < 0} means not known yet. Called often
 * (per file), so implementations throttle. Background auto-refresh uses it to publish
 * progress to the auto_refresh table; see {@link RefreshProgress#describeProgress}.
 */
@FunctionalInterface
public interface ProgressListener {
    void update(String phase, long done, long total, String unit);
}
