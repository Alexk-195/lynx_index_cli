// @file_purpose Fake parse worker main for ParseWorkerPoolTest: speaks the worker protocol, answers with one element, can die, hang or send garbage on request.
// @keywords FakeParseWorker ParseWorkerPoolTest fake worker die hang garbage protocol test double
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;

/** Test double of lynxindex.parsing.ParseWorkerMain (same wire format, constants copied: the real one is package-private). */
public class FakeParseWorker {
    public static void main(String[] args) throws Exception {
        DataInputStream in = new DataInputStream(new BufferedInputStream(System.in));
        DataOutputStream out = new DataOutputStream(new BufferedOutputStream(new FileOutputStream(FileDescriptor.out)));
        if (args.length > 0 && args[0].equals("noready")) {
            out.write("hello".getBytes(StandardCharsets.UTF_8));
            out.flush();
            return;
        }
        out.writeInt(0x4C595850);
        out.flush();
        while (true) {
            int len;
            try {
                len = in.readInt();
            } catch (java.io.EOFException e) {
                return;
            }
            int ll = in.readInt();
            in.readFully(new byte[ll]);
            in.readLong();
            byte[] data = new byte[in.readInt()];
            in.readFully(data);
            String s = new String(data, StandardCharsets.ISO_8859_1);
            if (s.contains("DIE")) Runtime.getRuntime().halt(7);
            if (s.contains("HANG")) Thread.sleep(Long.MAX_VALUE);
            if (s.contains("SLOW")) Thread.sleep(250);
            if (s.contains("GARBAGE")) {
                out.write("# A fatal error has been detected".getBytes(StandardCharsets.UTF_8));
                out.flush();
                continue;
            }
            String name = s.contains("BIG") ? "x".repeat(200_000) : "n" + data.length;
            out.writeInt(0x4C595852);
            out.writeByte(0);
            out.writeInt(1);
            writeString(out, "mth");
            writeString(out, name);
            writeString(out, null);
            out.writeInt(1);
            out.writeInt(2);
            writeString(out, "dä");
            out.writeBoolean(false);
            out.writeBoolean(false);
            out.writeBoolean(false);
            out.flush();
        }
    }

    private static void writeString(DataOutputStream out, String s) throws Exception {
        if (s == null) {
            out.writeInt(-1);
            return;
        }
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        out.writeInt(b.length);
        out.write(b);
    }
}
