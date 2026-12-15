// @file_purpose java.util.logging bridge for EventBus (ticket 2120): publishes WARNING+ log records as LogLine events; base of EventBus.LogHandler
// @keywords EventBusLogHandler java.util.logging Handler LogRecord publishLog install uninstall LOGGER_NAME feedback loop
package lynxindex;

import java.time.Instant;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

/**
 * A {@code java.util.logging} handler that publishes records of level WARNING and above as
 * {@link EventBus.LogLine}s. Records of the bus's own logger are skipped, so a failing subscriber
 * cannot feed itself. Install it on the {@code lynxindex} root logger ({@link #install}).
 * Callers use the nested {@link EventBus.LogHandler}.
 */
class EventBusLogHandler extends Handler {
    private final EventBus bus;
    /** The logger this handler is installed on; a strong reference so it is not collected. */
    private Logger root;

    EventBusLogHandler(EventBus bus) {
        this.bus = bus;
        setLevel(Level.WARNING);
    }

    @Override
    public void publish(LogRecord r) {
        if (r == null || !isLoggable(r) || EventBus.LOGGER_NAME.equals(r.getLoggerName())) return;
        String msg = r.getMessage();
        try {
            if (getFormatter() != null) msg = getFormatter().formatMessage(r);
            else if (r.getParameters() != null && msg != null) msg = java.text.MessageFormat.format(msg, r.getParameters());
        } catch (RuntimeException ignored) {
            // keep the raw message
        }
        if (r.getThrown() != null) {
            String t = r.getThrown().toString();
            msg = msg == null || msg.isEmpty() ? t : msg + " (" + t + ")";
        }
        bus.publishLog(Instant.ofEpochMilli(r.getMillis()), r.getLevel(), r.getLoggerName(), msg);
    }

    @Override
    public void flush() { }

    @Override
    public void close() { }

    /** Adds this handler to the {@code lynxindex} root logger (kept strongly referenced while installed). */
    public synchronized EventBusLogHandler install() {
        if (root == null) {
            root = Logger.getLogger(Log.ROOT);
            root.addHandler(this);
        }
        return this;
    }

    /** Removes this handler from the {@code lynxindex} root logger. Idempotent. */
    public synchronized void uninstall() {
        if (root != null) {
            root.removeHandler(this);
            root = null;
        }
    }
}
