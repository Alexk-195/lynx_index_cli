// @file_purpose WorkerProtocol: binary length-prefixed request/reply framing between ParseWorkerPool (supervisor) and ParseWorkerMain (child JVM).
// @keywords WorkerProtocol ParseWorkerPool ParseWorkerMain request reply READY MAGIC length-prefixed binary writeString readString no writeUTF Element rows OK TIMEOUT DEEP ERROR
package lynxindex.parsing;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Wire format of the element parse worker (ticket 2452). All integers are big endian (Data*Stream). Strings are an
 * int byte length followed by UTF-8 bytes, -1 = null; {@code writeUTF} is not used because it is limited to 64 KB
 * and real qualified names are larger (104 KB seen).
 *
 * <pre>
 * worker start : int READY_MAGIC
 * request      : int payloadLength, string language, long timeoutMs (cooperative deadline, 0 = none), int n, n bytes
 * reply        : int REPLY_MAGIC, byte status,
 *                OK      : int count, count times element row (kind, qualifiedName, returnType, startLine, endLine,
 *                          docText, docStartLine?, docEndLine?, parentIndex?)  (? = byte present flag, then int)
 *                TIMEOUT : long budgetMs
 *                DEEP    : (nothing)
 *                ERROR   : string exception simple name, string message
 * </pre>
 * The magic number in front of every reply lets the supervisor tell a real reply from text a dying JVM writes to
 * stdout. A closed stdin (EOF) tells the worker to exit.
 */
final class WorkerProtocol {
    private WorkerProtocol() {}

    static final int READY_MAGIC = 0x4C595850;
    static final int REPLY_MAGIC = 0x4C595852;
    static final byte OK = 0, TIMEOUT = 1, DEEP = 2, ERROR = 3;
    /** Sanity bound for one frame (a request is bounded by the file size limits; 1 GB is far above). */
    private static final int MAX_FRAME = 1 << 30;

    record Request(String language, long timeoutMs, byte[] data) {}

    /** A decoded reply; only the fields of its status are set. */
    record Reply(byte status, List<Element> elements, long budgetMs, String errorName, String errorMessage) {
        static Reply ok(List<Element> e) { return new Reply(OK, e, 0, null, null); }
        static Reply timeout(long ms) { return new Reply(TIMEOUT, null, ms, null, null); }
        static Reply deep() { return new Reply(DEEP, null, 0, null, null); }
        static Reply error(String name, String msg) { return new Reply(ERROR, null, 0, name, msg); }
    }

    static void writeString(DataOutputStream out, String s) throws IOException {
        if (s == null) {
            out.writeInt(-1);
            return;
        }
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        out.writeInt(b.length);
        out.write(b);
    }

    static String readString(DataInputStream in) throws IOException {
        int n = in.readInt();
        if (n == -1) return null;
        if (n < 0 || n > MAX_FRAME) throw new IOException("bad string length " + n);
        byte[] b = new byte[n];
        in.readFully(b);
        return new String(b, StandardCharsets.UTF_8);
    }

    private static void writeInteger(DataOutputStream out, Integer v) throws IOException {
        out.writeBoolean(v != null);
        if (v != null) out.writeInt(v);
    }

    private static Integer readInteger(DataInputStream in) throws IOException {
        return in.readBoolean() ? in.readInt() : null;
    }

    static void writeRequest(DataOutputStream out, String language, long timeoutMs, byte[] data) throws IOException {
        byte[] lang = language.getBytes(StandardCharsets.UTF_8);
        long len = 4L + lang.length + 8 + 4 + data.length;
        if (len > MAX_FRAME) throw new IOException("request too large: " + len);
        out.writeInt((int) len);
        out.writeInt(lang.length);
        out.write(lang);
        out.writeLong(timeoutMs);
        out.writeInt(data.length);
        out.write(data);
        out.flush();
    }

    /** The next request, or {@code null} at end of input. */
    static Request readRequest(DataInputStream in) throws IOException {
        int len;
        try {
            len = in.readInt();
        } catch (java.io.EOFException e) {
            return null;
        }
        if (len < 16 || len > MAX_FRAME) throw new IOException("bad request length " + len);
        String lang = readString(in);
        long timeout = in.readLong();
        int n = in.readInt();
        if (n < 0 || n > MAX_FRAME) throw new IOException("bad data length " + n);
        byte[] data = new byte[n];
        in.readFully(data);
        return new Request(lang, timeout, data);
    }

    static void writeReply(DataOutputStream out, Reply r) throws IOException {
        out.writeInt(REPLY_MAGIC);
        out.writeByte(r.status());
        switch (r.status()) {
            case OK -> {
                out.writeInt(r.elements().size());
                for (Element e : r.elements()) {
                    writeString(out, e.kind());
                    writeString(out, e.qualifiedName());
                    writeString(out, e.returnType());
                    out.writeInt(e.startLine());
                    out.writeInt(e.endLine());
                    writeString(out, e.docText());
                    writeInteger(out, e.docStartLine());
                    writeInteger(out, e.docEndLine());
                    writeInteger(out, e.parentIndex());
                }
            }
            case TIMEOUT -> out.writeLong(r.budgetMs());
            case DEEP -> { }
            default -> {
                writeString(out, r.errorName());
                writeString(out, r.errorMessage());
            }
        }
        out.flush();
    }

    /** @throws IOException on a malformed reply (bad magic, unknown status) or end of stream */
    static Reply readReply(DataInputStream in) throws IOException {
        int magic = in.readInt();
        if (magic != REPLY_MAGIC) throw new IOException("bad reply magic 0x" + Integer.toHexString(magic));
        byte status = in.readByte();
        switch (status) {
            case OK -> {
                int n = in.readInt();
                if (n < 0) throw new IOException("bad element count " + n);
                List<Element> list = new ArrayList<>(Math.min(n, 1 << 16));
                for (int i = 0; i < n; i++) {
                    String kind = readString(in), qn = readString(in), rt = readString(in);
                    int s = in.readInt(), e = in.readInt();
                    String doc = readString(in);
                    Integer ds = readInteger(in), de = readInteger(in), parent = readInteger(in);
                    list.add(new Element(kind, qn, rt, s, e, doc, ds, de, parent));
                }
                return Reply.ok(list);
            }
            case TIMEOUT -> { return Reply.timeout(in.readLong()); }
            case DEEP -> { return Reply.deep(); }
            case ERROR -> { return Reply.error(readString(in), readString(in)); }
            default -> throw new IOException("unknown reply status " + status);
        }
    }
}
