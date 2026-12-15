// @file_purpose ParseWorkerMain: main class of the child JVM that parses and extracts elements for ParseWorkerPool (stdin/stdout binary protocol, no DB).
// @keywords ParseWorkerMain parse worker child JVM stdin stdout WorkerProtocol handle test_hooks lynx.parseworker.test_hooks LYNX_TEST_CRASH LYNX_TEST_HANG LYNX_TEST_EXIT native crash containment
package lynxindex.parsing;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

/**
 * Long-lived child process of element indexing (ticket 2452). Reads requests (language plus file bytes) from stdin,
 * parses and extracts with the same extractors as the in-process path and writes the element rows to stdout
 * ({@link WorkerProtocol}). It never touches the database: every write stays in the supervisor, so a native crash
 * here costs one file, not the server. stdin EOF means exit.
 *
 * <p>System.out is redirected to stderr at start so stray prints cannot corrupt the protocol stream.
 *
 * <p>Test-only hooks, active only with {@code -Dlynx.parseworker.test_hooks=true} (never passed in production):
 * a file whose bytes contain {@code LYNX_TEST_CRASH} crashes this JVM natively with a SIGSEGV (hs_err written), {@code LYNX_TEST_HANG}
 * sleeps forever, {@code LYNX_TEST_EXIT} exits with code 3. They are only ever reached in this child process.
 */
public final class ParseWorkerMain {
    private ParseWorkerMain() {}

    /** System property that enables the test hooks. */
    public static final String TEST_HOOKS_PROPERTY = "lynx.parseworker.test_hooks";
    public static final String HOOK_CRASH = "LYNX_TEST_CRASH";
    public static final String HOOK_HANG = "LYNX_TEST_HANG";
    public static final String HOOK_EXIT = "LYNX_TEST_EXIT";

    public static void main(String[] args) throws Exception {
        DataInputStream in = new DataInputStream(new BufferedInputStream(System.in, 1 << 16));
        DataOutputStream out = new DataOutputStream(new BufferedOutputStream(new FileOutputStream(FileDescriptor.out), 1 << 16));
        System.setOut(System.err);
        Map<String, ElementIndexer.Extractor> extractors = ParserRegistry.extractors();
        boolean hooks = Boolean.getBoolean(TEST_HOOKS_PROPERTY);
        out.writeInt(WorkerProtocol.READY_MAGIC);
        out.flush();
        WorkerProtocol.Request req;
        while ((req = WorkerProtocol.readRequest(in)) != null) {
            if (hooks) testHook(req.data());
            WorkerProtocol.Reply reply = handle(extractors, req);
            WorkerProtocol.writeReply(out, reply);
            if (reply.status() == WorkerProtocol.ERROR && "OutOfMemoryError".equals(reply.errorName())) {
                Runtime.getRuntime().halt(2); // heap state is unreliable now; the supervisor respawns
            }
        }
    }

    /** Parses one request; failures become reply statuses (same classification as {@link ElementIndexer}). */
    static WorkerProtocol.Reply handle(Map<String, ElementIndexer.Extractor> extractors, WorkerProtocol.Request req) {
        ElementIndexer.Extractor ex = extractors.get(req.language());
        if (ex == null) {
            return WorkerProtocol.Reply.error("IllegalArgumentException", "no extractor for language " + req.language());
        }
        ParseDeadline deadline = ParseDeadline.afterMillis(req.timeoutMs());
        try {
            List<Element> elements = ex.extract(req.data(), deadline);
            return WorkerProtocol.Reply.ok(elements);
        } catch (ParseDeadline.ParseTimeoutException e) {
            return WorkerProtocol.Reply.timeout(e.millis());
        } catch (StackOverflowError e) {
            return WorkerProtocol.Reply.deep();
        } catch (OutOfMemoryError e) {
            return WorkerProtocol.Reply.error("OutOfMemoryError", "worker heap exhausted");
        } catch (RuntimeException | LinkageError e) {
            for (Throwable c = e.getCause(); c != null; c = c.getCause()) {
                if (c instanceof StackOverflowError) return WorkerProtocol.Reply.deep();
                if (c instanceof ParseDeadline.ParseTimeoutException t) return WorkerProtocol.Reply.timeout(t.millis());
            }
            return WorkerProtocol.Reply.error(e.getClass().getSimpleName(), e.getMessage());
        }
    }

    private static void testHook(byte[] data) throws Exception {
        String s = new String(data, StandardCharsets.ISO_8859_1);
        if (s.contains(HOOK_CRASH)) {
            // A real SIGSEGV inside this JVM (strlen of a bad address): the VM crash handler writes hs_err.
            var strlen = Linker.nativeLinker().downcallHandle(
                Linker.nativeLinker().defaultLookup().find("strlen").orElseThrow(),
                FunctionDescriptor.of(ValueLayout.JAVA_LONG, ValueLayout.ADDRESS));
            try {
                long n = (long) strlen.invokeExact(MemorySegment.ofAddress(0xdeadbeefL));
                System.err.println("unreachable " + n);
            } catch (Throwable t) {
                throw new IllegalStateException(t);
            }
        }
        if (s.contains(HOOK_HANG)) {
            Thread.sleep(Long.MAX_VALUE);
        }
        if (s.contains(HOOK_EXIT)) {
            Runtime.getRuntime().halt(3);
        }
    }
}
