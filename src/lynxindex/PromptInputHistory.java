// @file_purpose History of the interactive prompt: up/down navigation keeping the unsent draft, size bound, no repeated entries, optional persistence to a 0600 file shared safely by concurrent sessions, reverse substring search
// @keywords goBack goForward resetCursor draft savedCurrent persistent history file history_file history_size 0600 owner-only FileLock lock file atomic rename ATOMIC_MOVE concurrent sessions escape newline searchBackward reverse-i-search
package lynxindex;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.logging.Logger;

/**
 * Input history of a prompt (ticket 1992).
 *
 * <p>Navigation: {@link #goBack(String)} saves the unsent draft on the first step;
 * {@link #goForward()} past the newest entry returns it again.
 *
 * <p>Bound and duplicates: at most {@link #maxSize()} entries are kept (oldest dropped); an entry
 * equal to the newest one is not added again. Blank entries are ignored.
 *
 * <p>Persistence ({@link #open(Path, int)}): the file holds one entry per line, oldest first,
 * with {@code \} written as {@code \\}, newline as {@code \n} and CR as {@code \r}. It is
 * created owner-read/write only (0600; arguments are not filtered, so the file must not be
 * readable by others). Every {@link #add(String)} re-reads the file under an exclusive lock on
 * {@code <file>.lock}, appends, trims to the bound and replaces the file by an atomic rename, so
 * concurrent sessions (threads or processes) never lose or corrupt each other's entries and a
 * reader never sees a half-written file. The in-memory list is this session's view: the entries
 * loaded at start plus its own additions (like bash). Persistence failures are logged and the
 * history keeps working in memory.
 */
public class PromptInputHistory {

    /** Default number of entries kept. */
    public static final int DEFAULT_MAX_SIZE = 1000;

    private static final Logger LOG = Log.get("history");
    /** Serialises writers of this JVM: a FileLock is per process, threads would overlap. */
    private static final Object JVM_LOCK = new Object();
    private static final Set<PosixFilePermission> OWNER_RW = PosixFilePermissions.fromString("rw-------");

    private final List<String> history = new ArrayList<>();
    private final int maxSize;
    private final Path file;
    private int cursor = -1;           // index into history; -1 = at current input
    private String savedCurrent = null; // input saved when navigation begins

    /** In-memory history with the default bound. */
    public PromptInputHistory() {
        this(DEFAULT_MAX_SIZE);
    }

    /** In-memory history keeping at most {@code maxSize} entries. */
    public PromptInputHistory(int maxSize) {
        this(maxSize, null);
    }

    private PromptInputHistory(int maxSize, Path file) {
        if (maxSize < 1) throw new IllegalArgumentException("maxSize must be >= 1: " + maxSize);
        this.maxSize = maxSize;
        this.file = file;
    }

    /**
     * History backed by {@code file}: loads its entries (a missing file is an empty history) and
     * persists every {@link #add(String)}. An unreadable file is logged and starts empty.
     */
    public static PromptInputHistory open(Path file, int maxSize) {
        PromptInputHistory h = new PromptInputHistory(maxSize, file.toAbsolutePath());
        try {
            for (String e : readEntries(h.file)) h.addInMemory(e);
            restrictPermissions(h.file);
        } catch (IOException e) {
            LOG.warning("cannot read history file " + h.file + ": " + e.getMessage());
        }
        return h;
    }

    /**
     * History file from the config: {@code history_file} (relative = next to the database file;
     * blank or {@code None} = no persistence) bounded by {@code history_size}.
     */
    public static PromptInputHistory fromConfig(LynxIndexConfiguration config) {
        int max = config.get_history_size();
        Path p = historyPath(config);
        return p == null ? new PromptInputHistory(max) : open(p, max);
    }

    /** The configured history file, resolved against the database directory, or null if disabled. */
    public static Path historyPath(LynxIndexConfiguration config) {
        String f = config.history_file;
        if (ConfigValues.isUnset(f)) return null;
        Path p = Path.of(f.trim());
        if (!p.isAbsolute() && config.database_name != null) {
            Path dbDir = Path.of(config.database_name).toAbsolutePath().getParent();
            if (dbDir != null) p = dbDir.resolve(p);
        }
        return p;
    }

    /** Backing file, or null for an in-memory history. */
    public Path file() { return file; }

    public int maxSize() { return maxSize; }

    /**
     * Add an entry, reset the navigation cursor and (if backed by a file) persist it. Blank
     * entries and a repeat of the newest entry are ignored.
     */
    public void add(String input) {
        resetCursor();
        if (!addInMemory(input)) return;
        if (file != null) {
            try {
                persist(input);
            } catch (IOException | RuntimeException e) {
                LOG.warning("cannot write history file " + file + ": " + e.getMessage());
            }
        }
    }

    private boolean addInMemory(String input) {
        if (input == null || input.isBlank()) return false;
        if (!history.isEmpty() && history.get(history.size() - 1).equals(input)) return false;
        history.add(input);
        while (history.size() > maxSize) history.remove(0);
        return true;
    }

    /**
     * Move back one step in history.
     * On the first call the current buffer contents are saved so they can be restored later.
     * Returns null only when the history is empty; at the oldest entry it stays there.
     */
    public String goBack(String currentInput) {
        if (history.isEmpty()) return null;
        if (cursor == -1) {
            savedCurrent = currentInput;
            cursor = history.size() - 1;
        } else if (cursor > 0) {
            cursor--;
        }
        return history.get(cursor);
    }

    /**
     * Move forward one step in history.
     * Returns the saved current input when moving past the newest entry, resetting navigation.
     * Returns null when not currently navigating.
     */
    public String goForward() {
        if (cursor == -1) return null;
        cursor++;
        if (cursor >= history.size()) {
            String result = savedCurrent != null ? savedCurrent : "";
            resetCursor();
            return result;
        }
        return history.get(cursor);
    }

    /** Reset the navigation cursor without affecting the history list. */
    public void resetCursor() {
        cursor = -1;
        savedCurrent = null;
    }

    public List<String> getHistory() {
        return Collections.unmodifiableList(history);
    }

    public int size() { return history.size(); }

    /**
     * Index of the newest entry at or before {@code from} that contains {@code query}
     * (case-sensitive), or -1. An empty query matches nothing.
     */
    public int searchBackward(String query, int from) {
        if (query == null || query.isEmpty()) return -1;
        for (int i = Math.min(from, history.size() - 1); i >= 0; i--) {
            if (history.get(i).contains(query)) return i;
        }
        return -1;
    }

    // ------------------------------------------------------------------ file format

    /** Encodes one entry as one line. */
    static String encode(String entry) {
        StringBuilder sb = new StringBuilder(entry.length() + 8);
        for (int i = 0; i < entry.length(); i++) {
            char c = entry.charAt(i);
            switch (c) {
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                default -> sb.append(c);
            }
        }
        return sb.toString();
    }

    /** Inverse of {@link #encode(String)}; an unknown escape keeps the character after the backslash. */
    static String decode(String line) {
        StringBuilder sb = new StringBuilder(line.length());
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == '\\' && i + 1 < line.length()) {
                char n = line.charAt(++i);
                sb.append(n == 'n' ? '\n' : n == 'r' ? '\r' : n);
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private static List<String> readEntries(Path f) throws IOException {
        List<String> out = new ArrayList<>();
        if (!Files.exists(f)) return out;
        for (String line : Files.readAllLines(f, StandardCharsets.UTF_8)) {
            if (!line.isEmpty()) out.add(decode(line));
        }
        return out;
    }

    private void persist(String entry) throws IOException {
        Path dir = file.getParent();
        if (dir != null) Files.createDirectories(dir);
        Path lockPath = file.resolveSibling(file.getFileName() + ".lock");
        synchronized (JVM_LOCK) {
            createOwnerOnly(lockPath);
            try (FileChannel ch = FileChannel.open(lockPath, StandardOpenOption.WRITE);
                 FileLock ignored = ch.lock()) {
                List<String> entries = readEntries(file);
                if (entries.isEmpty() || !entries.get(entries.size() - 1).equals(entry)) entries.add(entry);
                int drop = Math.max(0, entries.size() - maxSize);
                StringBuilder sb = new StringBuilder();
                for (String e : entries.subList(drop, entries.size())) sb.append(encode(e)).append('\n');
                Path tmp = Files.createTempFile(dir, file.getFileName() + ".", ".tmp", ownerOnlyAttr());
                try {
                    Files.writeString(tmp, sb, StandardCharsets.UTF_8);
                    restrictPermissions(tmp);
                    try {
                        Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                    } catch (AtomicMoveNotSupportedException e) {
                        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
                    }
                } finally {
                    Files.deleteIfExists(tmp);
                }
            }
        }
    }

    private static void createOwnerOnly(Path p) throws IOException {
        try {
            Files.createFile(p, ownerOnlyAttr());
        } catch (FileAlreadyExistsException e) {
            // fine
        }
    }

    private static FileAttribute<?>[] ownerOnlyAttr() {
        return isPosix() ? new FileAttribute<?>[] {PosixFilePermissions.asFileAttribute(OWNER_RW)}
                         : new FileAttribute<?>[0];
    }

    /** Sets 0600 on an existing file (no-op on non-POSIX file systems). */
    private static void restrictPermissions(Path p) throws IOException {
        if (isPosix() && Files.exists(p)) Files.setPosixFilePermissions(p, OWNER_RW);
    }

    private static boolean isPosix() {
        return java.nio.file.FileSystems.getDefault().supportedFileAttributeViews().contains("posix");
    }
}
