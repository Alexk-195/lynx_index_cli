// @file_purpose Shared helpers of DocRegistryGeneratorTest: run JTL templates of commands/ on a def in a temp project (jtlRun, jtlBodies, jtlOutput), temp def builders
// @keywords DocRegistryJtl helper JTL temp project jtlRun jtlBodies jtlOutput template twoCommandDef nameRefDef commands.def merge
import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.*;
import java.util.*;
import java.util.stream.*;

/** Package-private helpers for DocRegistryGeneratorTest; runs the real JTL templates in a temp project. No tests here. */
final class DocRegistryJtl {

    private DocRegistryJtl() {}

    /** Def with command(aaa) public name zz_pub (text under test in {@code bodyA}) and command(bbb) with public name bbb. */
    static String nameRefDef(String bodyA) {
        return "commands\n{\ngroup(g, \"G\")\n{\n"
            + "command(aaa)\n{\nlane(read)\nclass(AaaCommand)\npublic_name(zz_pub)\nmcp_tool(true)\ndescription(\"Does A\")\n"
            + "first_argument(q, string, true, \"\", \"query\")\n" + bodyA + "\n}\n"
            + "command(bbb)\n{\nlane(read)\nclass(BbbCommand)\npublic_name(bbb)\nmcp_tool(true)\ndescription(\"Does B\")\n}\n}\n}\n";
    }
    /** Runs mcp_tools.jtl on two commands aaa and bbb with the given class lines (and the default public names); returns the JTL exception text or "". */
    static String jtlOutput(String classA, String classB) throws Exception {
        return jtlBodies(classA + "\npublic_name(aaa)", classB + "\npublic_name(bbb)");
    }

    /** Runs mcp_tools.jtl on two commands aaa and bbb with the given extra lines (class, public_name, alias...); returns the JTL exception text or "". */
    static String jtlBodies(String bodyA, String bodyB) throws Exception {
        return jtlRun(twoCommandDef(bodyA, bodyB), List.of("mcp_tools"), List.of()).get("out");
    }

    static String twoCommandDef(String bodyA, String bodyB) {
        return "commands\n{\ngroup(g, \"G\")\n{\n"
            + "command(aaa)\n{\nlane(read)\nmcp_tool(true)\ndescription(\"A\")\n" + bodyA + "\n}\n"
            + "command(bbb)\n{\nlane(read)\nmcp_tool(true)\ndescription(\"B\")\n" + bodyB + "\n}\n}\n}\n";
    }

    /**
     * Runs the given JTL templates (in this order, with their headers) of commands/ on {@code def} in a temp project.
     * The result maps "out" to the JTL exception text ("" = success) and each requested file of the project to its content.
     */
    static Map<String, String> jtlRun(String def, List<String> templates, List<String> readFiles) throws Exception {
        return jtlRun(def, templates, readFiles, Map.of());
    }

    /** Like jtlRun, plus the given commands/docs files (file name -> content) in the temp project. */
    static Map<String, String> jtlRun(String def, List<String> templates, List<String> readFiles, Map<String, String> docs) throws Exception {
        Path root = Path.of("").toAbsolutePath();
        Path jtl = root.resolve("external/jtl/build/jtl.sh");
        assertTrue(Files.isRegularFile(jtl), "JTL not found at " + jtl + " (./run.sh prepare-repo)");
        Path tmp = Files.createTempDirectory("jtl_check");
        try {
            Files.createDirectories(tmp.resolve("commands"));
            Files.createDirectories(tmp.resolve("build/generated"));
            Files.createDirectories(tmp.resolve("src/lynxindex/commands"));
            Files.createDirectories(tmp.resolve("docs"));
            if (!docs.isEmpty()) {
                Files.createDirectories(tmp.resolve("commands/docs"));
                for (Map.Entry<String, String> d : docs.entrySet()) Files.writeString(tmp.resolve("commands/docs").resolve(d.getKey()), d.getValue());
            }
            StringBuilder project = new StringBuilder("lynx_index\n{\n");
            for (String t : templates) {
                for (String ext : List.of(".jtl", ".jtl_header")) {
                    Path src = root.resolve("commands").resolve(t + ext);
                    if (Files.isRegularFile(src)) Files.copy(src, tmp.resolve("commands").resolve(t + ext));
                }
                project.append(template(t));
            }
            Files.writeString(tmp.resolve("build/generated/commands.def"), def);
            Files.writeString(tmp.resolve("p.jtlp"), project.append("}\n").toString());
            Process proc = new ProcessBuilder(jtl.toString(), tmp.resolve("p.jtlp").toString())
                .directory(tmp.toFile()).redirectErrorStream(true).start();
            String out = new String(proc.getInputStream().readAllBytes());
            proc.waitFor();
            Map<String, String> result = new HashMap<>();
            result.put("out", out.contains("Exception") ? out : "");
            for (String f : readFiles) {
                Path p = tmp.resolve(f);
                result.put(f, Files.isRegularFile(p) ? Files.readString(p) : null);
            }
            return result;
        } finally {
            try (Stream<Path> w = Files.walk(tmp)) {
                w.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
            }
        }
    }

    static String template(String name) {
        return "    " + name + "\n    {\n        folder(\"commands\")\n        template(\"" + name + ".jtl\")\n"
            + "        defs\n        {\n            def(\"../build/generated/commands.def\")\n        }\n    }\n";
    }
}
