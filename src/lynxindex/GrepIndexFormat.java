// @file_purpose On-disk format of the grep trigram index (ticket 3022): segment header, deletion bitset file, manifest.json with atomic replace, CRC helpers and the corruption exception.
// @keywords GrepIndexFormat segment header magic LGTI format version CRC32 deletion bitset LGTD manifest.json atomic rename ATOMIC_MOVE building complete little endian corrupt truncated grepidx seg lgti del ticket 3022
package lynxindex;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import java.util.zip.CRC32;

/**
 * Constants and small file formats of the grep index; the segment layout is documented in {@code docs/grep_index.md}.
 * All integers are little endian.
 */
public final class GrepIndexFormat {

    private GrepIndexFormat() {}

    public static final int FORMAT_VERSION = 1;
    /** "LGTI" (lynx grep trigram index) as the first four bytes of a segment. */
    public static final int MAGIC = 0x4954474c;
    /** "LGTD" (deletion bitset file). */
    public static final int DEL_MAGIC = 0x4454474c;
    public static final int HEADER_SIZE = 128;
    /** Directory entry: gram (u32), doc count (u32), posting offset (u64, relative to the postings section). */
    public static final int DIR_ENTRY = 16;
    public static final String STATE_COMPLETE = "complete";
    public static final String STATE_BUILDING = "building";
    public static final String MANIFEST = "manifest.json";

    /** The segment (or its deletion file, or the manifest) is truncated, has a bad CRC or inconsistent offsets. */
    public static final class CorruptException extends IOException {
        public CorruptException(String msg) { super(msg); }
    }

    static ByteBuffer le(int n) {
        return ByteBuffer.allocate(n).order(ByteOrder.LITTLE_ENDIAN);
    }

    static ByteBuffer le(byte[] b) {
        return ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN);
    }

    static long crc(byte[] b, int off, int len) {
        CRC32 c = new CRC32();
        c.update(b, off, len);
        return c.getValue();
    }

    public static String segmentName(int n) { return "seg-" + n + ".lgti"; }

    public static String deletionName(String segment) { return segment.replaceFirst("\\.lgti$", ".del"); }

    /** Writes {@code bytes} to {@code target} through a temp file in the same directory, fsync and atomic rename. */
    static void writeAtomic(Path target, byte[] bytes) throws IOException {
        Path tmp = target.resolveSibling(target.getFileName() + ".tmp");
        try (FileChannel ch = FileChannel.open(tmp, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE)) {
            ByteBuffer bb = ByteBuffer.wrap(bytes);
            while (bb.hasRemaining()) ch.write(bb);
            ch.force(true);
        }
        moveAtomic(tmp, target);
    }

    static void moveAtomic(Path tmp, Path target) throws IOException {
        try {
            Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Deletion bitset: magic, version, doc count, 64-bit words, CRC32 of everything before it
    // ---------------------------------------------------------------------------------------------

    static void writeDeletions(Path file, int docCount, BitSet deleted) throws IOException {
        long[] words = deleted.toLongArray();
        int nWords = (docCount + 63) / 64;
        ByteBuffer bb = le(12 + nWords * 8 + 4);
        bb.putInt(DEL_MAGIC).putInt(FORMAT_VERSION).putInt(docCount);
        for (int i = 0; i < nWords; i++) bb.putLong(i < words.length ? words[i] : 0L);
        bb.putInt((int) crc(bb.array(), 0, bb.position()));
        writeAtomic(file, bb.array());
    }

    /** Reads a deletion file; a missing file is an empty set. Throws {@link CorruptException} on any inconsistency. */
    static BitSet readDeletions(Path file, int docCount) throws IOException {
        if (!Files.exists(file)) return new BitSet(docCount);
        byte[] b = Files.readAllBytes(file);
        int nWords = (docCount + 63) / 64;
        if (b.length != 12 + nWords * 8 + 4) throw new CorruptException("deletion file size mismatch: " + file);
        ByteBuffer bb = le(b);
        if (bb.getInt() != DEL_MAGIC) throw new CorruptException("bad deletion magic: " + file);
        if (bb.getInt() != FORMAT_VERSION) throw new CorruptException("unsupported deletion version: " + file);
        if (bb.getInt() != docCount) throw new CorruptException("deletion doc count mismatch: " + file);
        if ((int) crc(b, 0, b.length - 4) != bb.getInt(b.length - 4)) throw new CorruptException("deletion CRC mismatch: " + file);
        long[] words = new long[nWords];
        for (int i = 0; i < nWords; i++) words[i] = bb.getLong();
        return BitSet.valueOf(words);
    }

    // ---------------------------------------------------------------------------------------------
    // Manifest: per source, replaced by atomic rename
    // ---------------------------------------------------------------------------------------------

    /** {@code manifest.json}: format version, state, next segment number, build time and the live segment files in creation order. */
    public static final class Manifest {
        public int format = FORMAT_VERSION;
        public String state = STATE_BUILDING;
        public int nextSegment = 1;
        /** Epoch milliseconds when the index last became {@code complete} (a build or rebuild); 0 when unknown. Optional in the file. */
        public long builtAt;
        public final List<String> segments = new ArrayList<>();

        private static final ObjectMapper MAPPER = new ObjectMapper();

        /** Loads the manifest of {@code dir}; null when there is none. */
        public static Manifest load(Path dir) throws IOException {
            Path f = dir.resolve(MANIFEST);
            if (!Files.exists(f)) return null;
            JsonNode n;
            try {
                n = MAPPER.readTree(Files.readAllBytes(f));
            } catch (IOException e) {
                throw new CorruptException("unreadable manifest: " + e.getMessage());
            }
            if (n == null || !n.isObject() || !n.path("format").isInt() || !n.path("segments").isArray()
                    || !n.path("state").isTextual() || !n.path("next_segment").isInt()) {
                throw new CorruptException("malformed manifest: " + f);
            }
            Manifest m = new Manifest();
            m.format = n.get("format").asInt();
            if (m.format != FORMAT_VERSION) throw new CorruptException("unsupported manifest format " + m.format);
            m.state = n.get("state").asText();
            m.nextSegment = n.get("next_segment").asInt();
            m.builtAt = n.path("built_at").asLong(0);
            for (JsonNode s : n.get("segments")) m.segments.add(s.asText());
            return m;
        }

        /** Atomically replaces {@code dir/manifest.json}. */
        public void save(Path dir) throws IOException {
            ObjectNode n = MAPPER.createObjectNode();
            n.put("format", format);
            n.put("state", state);
            n.put("next_segment", nextSegment);
            n.put("built_at", builtAt);
            ArrayNode a = n.putArray("segments");
            segments.forEach(a::add);
            writeAtomic(dir.resolve(MANIFEST), MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(n).getBytes(StandardCharsets.UTF_8));
        }
    }
}
