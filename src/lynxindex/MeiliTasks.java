// @file_purpose Meilisearch async task polling for MeiliClient: waitForTask(s), awaitTerminal, queue draining
// @keywords Meilisearch task polling waitForTask waitForTasks awaitTerminal drainTaskQueue countPendingTasks queryTasks deadline timeout
package lynxindex;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Internal helper of {@link MeiliClient}; public only so the default-package test {@code MeiliTasksWaitForTasksBoundTest} can reach the bound helpers. */
public final class MeiliTasks {
    private static final ObjectMapper MAPPER = MeiliHttp.MAPPER;
    private final MeiliHttp http;

    /**
     * Upper bound for {@link #waitForTaskNoTimeout}; a task stuck longer fails instead of hanging. Index-wide tasks
     * (settings change, compaction) re-process every document, so on a large index (400k chunks, 27 GB) they run
     * for many minutes: 4 hours.
     */
    public static final long NO_TIMEOUT_WAIT_LIMIT_MS = 4L * 60 * 60 * 1000;

    /** Effective limit; set once at start-up from config {@code meili_task_timeout_minutes}. */
    private static volatile long waitLimitMs = NO_TIMEOUT_WAIT_LIMIT_MS;

    /** Sets the wait limit in minutes (the typed config value); a non-positive value keeps the default. */
    public static void configureWaitLimit(long minutes) {
        waitLimitMs = minutes > 0 ? minutes * 60_000L : NO_TIMEOUT_WAIT_LIMIT_MS;
    }

    MeiliTasks(MeiliHttp http) { this.http = http; }

    /**
     * Core polling loop, extracted for unit testability.
     * Polls {@code fetcher} until it returns {@code "succeeded"} or throws.
     * If {@code timeoutMs > 0}, throws {@link IOException} once the deadline passes.
     * If {@code timeoutMs <= 0}, polls indefinitely until terminal state.
     */
    static void awaitTerminal(long taskUid, long timeoutMs, MeiliClient.TaskStatusFetcher fetcher)
            throws IOException, InterruptedException {
        long deadline = (timeoutMs > 0) ? System.currentTimeMillis() + timeoutMs : Long.MAX_VALUE;
        while (true) {
            String status = fetcher.fetch(taskUid); // throws on failed/canceled/HTTP error
            if ("succeeded".equals(status)) return;
            if (System.currentTimeMillis() >= deadline) {
                String note = ("enqueued".equals(status) || "processing".equals(status))
                    ? "" : " (unexpected status)";
                throw new IOException("Timeout waiting for Meilisearch task " + taskUid
                    + " after " + timeoutMs + "ms, last status '" + status + "'" + note);
            }
            Thread.sleep(MeiliClient.POLL_INTERVAL_MS);
        }
    }

    private String fetchTaskStatus(long taskUid) throws IOException, InterruptedException {
        HttpRequest req = http.requestBuilder("/tasks/" + taskUid).GET().build();
        HttpResponse<String> resp = http.send(req);
        if (resp.statusCode() != 200) {
            throw new IOException("Failed to poll task " + taskUid + ": "
                + resp.statusCode() + " — " + resp.body());
        }
        JsonNode node = http.json(resp);
        String status = node.has("status") ? node.get("status").asText() : "unknown";
        if ("failed".equals(status)) {
            throw new IOException("Meilisearch task " + taskUid + " failed: "
                + (node.has("error") ? node.get("error").toString() : resp.body()));
        }
        if ("canceled".equals(status)) {
            throw new IOException("Meilisearch task " + taskUid + " was canceled");
        }
        return status;
    }

    /** Returns the full task object ({@code GET /tasks/<uid>}), e.g. to read its {@code details}. */
    JsonNode fetchTask(long taskUid) throws IOException, InterruptedException {
        HttpRequest req = http.requestBuilder("/tasks/" + taskUid).GET().build();
        HttpResponse<String> resp = http.send(req);
        if (resp.statusCode() != 200) {
            throw new IOException("Failed to read task " + taskUid + ": "
                + resp.statusCode() + " — " + resp.body());
        }
        return http.json(resp);
    }

    /**
     * Blocks until the Meilisearch task reaches a terminal state or {@code timeoutMs} elapses.
     *
     * @throws IOException if the task failed, was canceled, or the timeout expired
     */
    void waitForTask(long taskUid, long timeoutMs) throws IOException, InterruptedException {
        if (taskUid < 0) return;
        awaitTerminal(taskUid, timeoutMs, this::fetchTaskStatus);
    }

    /**
     * Blocks until every given task has left {@code enqueued}/{@code processing}, then reports
     * any that failed or were canceled.
     * <p>Meilisearch processes tasks per index in enqueue order, so a caller that pushes several
     * deletes and additions does not need to wait between them — enqueue everything, then wait
     * once here. Each poll costs a single {@code GET /tasks?uids=...} for the whole set instead
     * of one request (and one poll loop) per task, and letting the tasks queue up also lets
     * Meilisearch auto-batch consecutive document additions into one indexing pass.
     *
     * @param timeoutMs total budget for the wait; <= 0 = {@link #NO_TIMEOUT_WAIT_LIMIT_MS}
     * @throws IOException if the deadline passes or any task ended in failed/canceled
     */
    void waitForTasks(List<Long> taskUids, long timeoutMs)
            throws IOException, InterruptedException {
        waitForTasks(taskUids, timeoutMs, null);
    }

    /**
     * As {@link MeiliClient#waitForTasks(List, long)}, but reports the outstanding task count on every poll
     * so a caller can show progress while Meilisearch works through a large push.
     */
    void waitForTasks(List<Long> taskUids, long timeoutMs, MeiliClient.PendingListener listener)
            throws IOException, InterruptedException {
        List<Long> uids = taskUids.stream().filter(u -> u >= 0).distinct().toList();
        if (uids.isEmpty()) return;
        long limitMs = effectiveLimitMs(timeoutMs);
        long deadline = System.currentTimeMillis() + limitMs;
        while (true) {
            List<Long> pending = new ArrayList<>();
            for (List<Long> batch : MeiliBodies.partition(uids, TASK_QUERY_BATCH)) {
                for (JsonNode task : queryTasks(batch, "enqueued,processing")) {
                    pending.add(task.path("uid").asLong());
                }
            }
            if (listener != null) listener.onPending(pending, uids.size());
            if (pending.isEmpty()) break;
            // Cancellation point (#1973): the tasks are enqueued and finish without us; a caller
            // that must not stop here runs under CancelToken.shield().
            CancelToken.current().throwIfCancelled("stopped while waiting for " + pending.size()
                + " Meilisearch task(s); they finish on their own");
            if (System.currentTimeMillis() >= deadline) {
                throw new IOException(timeoutMessage(pending, uids.size(), limitMs));
            }
            Thread.sleep(MeiliClient.POLL_INTERVAL_MS);
        }
        for (List<Long> batch : MeiliBodies.partition(uids, TASK_QUERY_BATCH)) {
            for (JsonNode task : queryTasks(batch, "failed,canceled")) {
                throw new IOException("Meilisearch task " + task.path("uid").asLong() + " "
                    + task.path("status").asText() + ": " + task.path("error").toString());
            }
        }
    }

    /**
     * Effective wait limit of {@link #waitForTasks}: the caller's value when positive, otherwise
     * {@link #NO_TIMEOUT_WAIT_LIMIT_MS} so a stuck task can never block forever.
     */
    public static long effectiveLimitMs(long timeoutMs) {
        return timeoutMs > 0 ? timeoutMs : waitLimitMs;
    }

    /** Max pending uids named in a timeout message. */
    private static final int TIMEOUT_MESSAGE_UID_CAP = 10;

    /** Builds the timeout message: pending/total counts, limit, and the first pending uids (capped). */
    public static String timeoutMessage(List<Long> pending, int total, long limitMs) {
        int shown = Math.min(pending.size(), TIMEOUT_MESSAGE_UID_CAP);
        String more = pending.size() > shown ? " and " + (pending.size() - shown) + " more" : "";
        return "Timeout waiting for " + pending.size() + " of " + total
            + " Meilisearch task(s) after " + limitMs + "ms; pending uids: "
            + pending.subList(0, shown) + more;
    }

    /** Maximum task uids per {@code GET /tasks?uids=...} query, to keep the URL a sane length. */
    private static final int TASK_QUERY_BATCH = 100;

    /** Returns the task objects among {@code uids} that currently hold one of {@code statuses}. */
    private List<JsonNode> queryTasks(List<Long> uids, String statuses)
            throws IOException, InterruptedException {
        StringBuilder sb = new StringBuilder("/tasks?statuses=").append(statuses).append("&uids=");
        for (int i = 0; i < uids.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append(uids.get(i));
        }
        HttpRequest req = http.requestBuilder(sb.toString()).GET().build();
        HttpResponse<String> resp = http.send(req);
        if (resp.statusCode() != 200) {
            throw new IOException("Failed to poll tasks: " + resp.statusCode() + " — " + resp.body());
        }
        List<JsonNode> out = new ArrayList<>();
        for (JsonNode t : http.json(resp).path("results")) out.add(t);
        return out;
    }

    /**
     * Blocks until the Meilisearch task succeeds, bounded by {@link #NO_TIMEOUT_WAIT_LIMIT_MS}.
     * Use this for large pushes where processing time is unpredictable.
     *
     * @throws IOException if the task failed, was canceled, or the limit passed (message has uid and last status)
     */
    void waitForTaskNoTimeout(long taskUid) throws IOException, InterruptedException {
        if (taskUid < 0) return;
        awaitTerminal(taskUid, waitLimitMs, this::fetchTaskStatus);
    }

    /**
     * Returns the number of tasks in enqueued or processing state scoped to the given index.
     * Used by {@link MeiliClient#drainTaskQueue} to poll for completion.
     */
    int countPendingTasks(String indexName) throws IOException, InterruptedException {
        String url = "/tasks?indexUids=" + indexName + "&statuses=enqueued,processing";
        HttpRequest req = http.requestBuilder(url).GET().build();
        HttpResponse<String> resp = http.send(req);
        if (resp.statusCode() != 200) {
            throw new IOException("countPendingTasks failed for '" + indexName + "': "
                + resp.statusCode() + " — " + resp.body());
        }
        JsonNode root = http.json(resp);
        JsonNode results = root.path("results");
        if (results.isArray()) return results.size();
        // Meili also exposes a total field in some versions
        return root.path("total").asInt(0);
    }

    /**
     * Polls the Meilisearch task queue scoped to the given index until no tasks remain in
     * {@code enqueued} or {@code processing} state, or the timeout elapses.
     *
     * @param timeoutMs total budget in milliseconds; 0 = wait indefinitely
     * @throws IOException on poll failure or timeout
     */
    void drainTaskQueue(String indexName, long timeoutMs)
            throws IOException, InterruptedException {
        long deadline = (timeoutMs > 0) ? System.currentTimeMillis() + timeoutMs : Long.MAX_VALUE;
        while (true) {
            int pending = countPendingTasks(indexName);
            if (pending == 0) return;
            CancelToken.current().throwIfCancelled("stopped while draining the Meilisearch task queue ("
                + pending + " task(s) pending)"); // cancellation point (#1973)
            if (System.currentTimeMillis() >= deadline) {
                throw new IOException("Timeout draining task queue for index '" + indexName
                    + "' after " + timeoutMs + "ms (" + pending + " tasks still pending)");
            }
            Thread.sleep(MeiliClient.POLL_INTERVAL_MS);
        }
    }}
