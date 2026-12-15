// @file_purpose Shared configurable test command that blocks inside dispatch until released (or cancelled), replacing five per-test copies
// @keywords BlockingCommand test helper Command entered release latch cancellable chunked status log seenInside CancelToken
import lynxindex.*;
import lynxindex.commands.Command;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Test command that blocks until {@link #release} is counted down. Default: not chunked, not cancellable, waits on the
 * latch (up to {@code timeoutMs}) and prints "done". Configure with the fluent setters:
 * <ul>
 *   <li>{@link #chunked()} - report chunked (exclusive command holds no DB gate while blocked)</li>
 *   <li>{@link #cancellable(String)} - cancellable; polls the CancelToken every 2 ms instead of awaiting the latch,
 *       and returns without "done" if interrupted</li>
 *   <li>{@link #log(List)} - append "hotword:start" / "hotword:end" to the list</li>
 *   <li>{@link #status(String)} - print a progress status before signalling {@link #entered}</li>
 *   <li>{@link #announce()} / {@link #quiet()} - print "hotword started" / suppress the final "hotword done"</li>
 *   <li>{@link #timeout(long)} - maximum block time in ms (default 10 000)</li>
 * </ul>
 */
final class BlockingCommand extends Command {
    final CountDownLatch entered = new CountDownLatch(1);
    final CountDownLatch release = new CountDownLatch(1);
    volatile ConsoleOutput seenInside;

    private long timeoutMs = 10_000;
    private boolean chunked;
    private String cancelMessage; // non-null: cancellable, polling mode
    private List<String> log;
    private String status;
    private boolean announce;
    private boolean printDone = true;
    private String doneText;

    BlockingCommand(String hotword) {
        super(hotword, "test command that blocks");
    }

    BlockingCommand chunked() { chunked = true; return this; }
    BlockingCommand cancellable(String message) { cancelMessage = message; chunked = true; return this; }
    BlockingCommand log(List<String> l) { log = l; return this; }
    BlockingCommand status(String s) { status = s; announce = true; return this; }
    BlockingCommand announce() { announce = true; return this; }
    BlockingCommand quiet() { printDone = false; return this; }
    BlockingCommand timeout(long ms) { timeoutMs = ms; return this; }
    /** Text printed at the end instead of "hotword done". */
    BlockingCommand doneText(String t) { doneText = t; return this; }

    @Override public boolean isChunked() { return chunked; }
    @Override public boolean isCancellable() { return cancelMessage != null; }

    @Override
    public void execute(LynxIndexCLI cli, String arg) {
        if (log != null) log.add(getHotword() + ":start");
        seenInside = cli.getConsole();
        if (announce) cli.getConsole().println(getHotword() + " started");
        if (status != null) cli.getConsole().printStatus(status);
        entered.countDown();
        if (cancelMessage != null) {
            long deadline = System.currentTimeMillis() + timeoutMs;
            while (release.getCount() > 0 && System.currentTimeMillis() < deadline) {
                CancelToken.current().throwIfCancelled(cancelMessage);
                try {
                    Thread.sleep(2);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        } else {
            try {
                assertTrue(release.await(timeoutMs, TimeUnit.MILLISECONDS));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        if (printDone) cli.getConsole().println(doneText != null ? doneText : getHotword() + " done");
        if (log != null) log.add(getHotword() + ":end");
    }
}
