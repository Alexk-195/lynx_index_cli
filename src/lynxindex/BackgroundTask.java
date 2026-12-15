// @file_purpose Interface for tasks that execute in the background thread
// @keywords getName run checkpoint LynxIndexCLI
package lynxindex;

public interface BackgroundTask {
    String getName();
    void run(LynxIndexCLI cli, Runnable checkpoint) throws Exception;
}
