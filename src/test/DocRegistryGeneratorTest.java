// @file_purpose Doc/registry generator checks (tickets 2985, 3040, 3051, 3052, 3057, 3058): JTL templates run on temp projects, generated files (PN.java, mcp_tools_overview.tex, mcp_tools_overview.md, docs/src outputs) up to date, generator error messages
// @keywords DocRegistryGeneratorTest JTL template generator up to date PN.java mcp_tools_overview.tex mcp_tools_overview.md text_docs docs/src public_name class(...) placeholder {{entity}} stale ./run.sh generate
import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.*;
import java.util.*;
import java.util.stream.*;
import org.junit.jupiter.api.*;

/**
 * The JTL generation side of the doc/registry consistency checks (see DocRegistryConsistencyTest for the pure def/doc checks):
 * the checked-in generated files must equal a fresh generation and the generator must reject bad defs. Helpers: DocRegistryJtl.
 */
@org.junit.jupiter.api.Tag("slow")
@org.junit.jupiter.api.parallel.Execution(org.junit.jupiter.api.parallel.ExecutionMode.CONCURRENT) // independent generator runs in temp dirs (ticket 3360)
class DocRegistryGeneratorTest {

    /**
     * docs/mcp_tools_overview.tex (ticket 3040) and docs/mcp_tools_overview.md are generated. Runs the JTL templates mcp_tools_overview.jtl and mcp_tools_overview_md.jtl on the current
     * commands/groups/*.def in a temp project (JTL needs the helper class of mcp_tools.jtl, so that template runs too) and
     * fails when the checked-in file differs. Fix: ./run.sh generate. Needs no LaTeX.
     */
    @Test
    void mcpToolsOverviews_areUpToDateWithTheDefs() throws Exception {
        Path root = Path.of("").toAbsolutePath();
        Path jtl = root.resolve("external/jtl/build/jtl.sh");
        assertTrue(Files.isRegularFile(jtl), "JTL not found at " + jtl + " (./run.sh prepare-repo)");
        Path tmp = Files.createTempDirectory("overview_fresh");
        try {
            Files.createDirectories(tmp.resolve("commands"));
            Files.createDirectories(tmp.resolve("build/generated"));
            Files.createDirectories(tmp.resolve("docs"));
            Files.createDirectories(tmp.resolve("src/lynxindex"));
            for (String f : List.of("mcp_tools.jtl", "mcp_tools.jtl_header", "mcp_tools_overview.jtl", "mcp_tools_overview.jtl_header", "mcp_tools_overview_md.jtl", "mcp_tools_overview_md.jtl_header")) {
                Files.copy(root.resolve("commands").resolve(f), tmp.resolve("commands").resolve(f));
            }
            StringBuilder def = new StringBuilder("commands\n{\n");   // same merge as merge_command_groups in scripts/run_generate.sh
            try (Stream<Path> s = Files.list(root.resolve("commands/groups"))) {
                for (Path g : s.filter(p -> p.toString().endsWith(".def")).sorted().toList()) def.append(Files.readString(g)).append('\n');
            }
            Files.writeString(tmp.resolve("build/generated/commands.def"), def.append("}\n").toString());
            Files.writeString(tmp.resolve("p.jtlp"), "lynx_index\n{\n"
                + DocRegistryJtl.template("mcp_tools") + DocRegistryJtl.template("mcp_tools_overview") + DocRegistryJtl.template("mcp_tools_overview_md") + "}\n");
            Process proc = new ProcessBuilder(jtl.toString(), tmp.resolve("p.jtlp").toString())
                .directory(tmp.toFile()).redirectErrorStream(true).start();
            String out = new String(proc.getInputStream().readAllBytes());
            assertTrue(proc.waitFor() == 0 && !out.contains("Exception"), "JTL failed:\n" + out);
            assertEquals(Files.readString(tmp.resolve("docs/mcp_tools_overview.tex")),
                Files.readString(root.resolve("docs/mcp_tools_overview.tex")),
                "docs/mcp_tools_overview.tex is stale: run ./run.sh generate and commit it");
            assertEquals(Files.readString(tmp.resolve("docs/mcp_tools_overview.md")),
                Files.readString(root.resolve("docs/mcp_tools_overview.md")),
                "docs/mcp_tools_overview.md is stale: run ./run.sh generate and commit it");
        } finally {
            try (Stream<Path> w = Files.walk(tmp)) {
                w.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
            }
        }
    }

    /**
     * Ticket 3051: the generator rejects a missing, duplicate and malformed class(...) with a message naming the command.
     * Runs the real JTL template (mcp_tools.jtl calls TemplateUtil.allCommands) on a tiny def in a temp project.
     */
    @Test
    void generator_rejectsMissingDuplicateAndInvalidClass() throws Exception {
        assertEquals("", DocRegistryJtl.jtlOutput("class(AaaCommand)", "class(BbbCommand)"));
        assertTrue(DocRegistryJtl.jtlOutput("", "class(BbbCommand)").contains("In command(aaa): missing class(<ClassName>)"));
        assertTrue(DocRegistryJtl.jtlOutput("class(AaaCommand)", "class(AAACommand)").contains("In command(bbb): class(AAACommand) is already used by command(aaa)"));
        assertTrue(DocRegistryJtl.jtlOutput("class(aaa_cmd)", "class(BbbCommand)").contains("In command(aaa): class(aaa_cmd) is not a valid class name"));
        assertTrue(DocRegistryJtl.jtlOutput("class(Aaa)", "class(BbbCommand)").contains("In command(aaa): class(Aaa) must end with 'Command'"));
        assertTrue(DocRegistryJtl.jtlOutput("class(AaaCommand, X)", "class(BbbCommand)").contains("In command(aaa): class(...) needs exactly one parameter"));
    }

    /**
     * Ticket 3052: PN.java is generated (checked in like McpToolRegistrar.java). Runs public_names.jtl (with mcp_tools.jtl,
     * whose TemplateUtil it uses) on the current defs in a temp project and fails when the checked-in file differs.
     */
    @Test
    void pnJava_isUpToDateWithTheDefs() throws Exception {
        StringBuilder def = new StringBuilder("commands\n{\n");   // same merge as merge_command_groups in scripts/run_generate.sh
        try (Stream<Path> s = Files.list(Path.of("commands/groups"))) {
            for (Path g : s.filter(p -> p.toString().endsWith(".def")).sorted().toList()) def.append(Files.readString(g)).append('\n');
        }
        Map<String, String> r = DocRegistryJtl.jtlRun(def.append("}\n").toString(), List.of("mcp_tools", "public_names"), List.of("src/lynxindex/PN.java"));
        assertEquals("", r.get("out"), "JTL failed");
        assertEquals(r.get("src/lynxindex/PN.java"), Files.readString(Path.of("src/lynxindex/PN.java")),
            "src/lynxindex/PN.java is stale: run ./run.sh generate and commit it");
        assertTrue(r.get("src/lynxindex/PN.java").startsWith("// @file_purpose"), "PN.java carries @file_purpose");
        assertTrue(r.get("src/lynxindex/PN.java").contains("Generated, do not edit"));
    }

    /** Ticket 3052: the generator rejects a missing, malformed and colliding public_name(...) and a bad entity name. */
    @Test
    void generator_rejectsBadPublicNamesAndCollisions() throws Exception {
        String c = "class(AaaCommand)";
        String d = "class(BbbCommand)";
        assertEquals("", DocRegistryJtl.jtlBodies(c + "\npublic_name(zz_pub)", d + "\npublic_name(bbb)"), "public != internal is fine");
        assertEquals("", DocRegistryJtl.jtlBodies(c + "\npublic_name(aaa)", d + "\npublic_name(bbb)"), "internal == own public is fine");
        assertTrue(DocRegistryJtl.jtlBodies(c, d + "\npublic_name(bbb)").contains("In command(aaa): missing public_name(<name>)"));
        assertTrue(DocRegistryJtl.jtlBodies(c + "\npublic_name(Zz)", d + "\npublic_name(bbb)").contains("In command(aaa): public_name(Zz) is not a valid name"));
        assertTrue(DocRegistryJtl.jtlBodies(c + "\npublic_name(zz, yy)", d + "\npublic_name(bbb)").contains("public_name(...) needs exactly one parameter"));
        // public vs other's public
        assertTrue(DocRegistryJtl.jtlBodies(c + "\npublic_name(same)", d + "\npublic_name(same)").contains("In command(bbb): public_name(same) collides with the public name of command(aaa)"));
        // public vs other's internal name
        assertTrue(DocRegistryJtl.jtlBodies(c + "\npublic_name(bbb)", d + "\npublic_name(bbb)").contains("In command(aaa): public_name(bbb) collides with the internal name of command(bbb)"));
        assertTrue(DocRegistryJtl.jtlBodies(c + "\npublic_name(aaa)", d + "\npublic_name(aaa)").contains("collides with the internal name of command(aaa)"));
        // alias vs other's public / internal, and vs the own public name or internal name
        assertTrue(DocRegistryJtl.jtlBodies(c + "\npublic_name(zz_pub)", d + "\npublic_name(bbb)\nalias(zz_pub)").contains("alias(zz_pub) of command(bbb) collides with the public name of command(aaa)"));
        assertTrue(DocRegistryJtl.jtlBodies(c + "\npublic_name(aaa)", d + "\npublic_name(bbb)\nalias(aaa)").contains("alias(aaa) of command(bbb) collides with the internal name of command(aaa)"));
        assertTrue(DocRegistryJtl.jtlBodies(c + "\npublic_name(zz_pub)\nalias(aaa)", d + "\npublic_name(bbb)").contains("alias(aaa) of command(aaa) collides"));
        assertTrue(DocRegistryJtl.jtlBodies(c + "\npublic_name(zz_pub)\nalias(zz_pub)", d + "\npublic_name(bbb)").contains("alias(zz_pub) of command(aaa) collides"));
        // internal name vs other's alias: command(bbb) has alias(aaa), command(aaa) has the internal name aaa
        assertTrue(DocRegistryJtl.jtlBodies(c + "\npublic_name(zz_pub)", d + "\npublic_name(zz_b)\nalias(AAA)").contains("alias(AAA) of command(bbb) collides with the internal name of command(aaa)"));
        // the entity name becomes a PN field: Java identifier, no keyword
        String def = "commands\n{\ngroup(g, \"G\")\n{\ncommand(class)\n{\nlane(read)\nclass(KwCommand)\npublic_name(class)\n}\n}\n}\n";
        assertTrue(DocRegistryJtl.jtlRun(def, List.of("mcp_tools"), List.of()).get("out").contains("must be a valid Java identifier and no Java keyword"));
    }

    /**
     * Ticket 3052: a command whose public name differs from its entity name: the generated class passes the PUBLIC name to
     * super(...) and returns the entity name from getInternalName(); McpToolRegistrar names the tool by the public name,
     * accepts public name, internal name and aliases as case labels (deduplicated: no duplicate label when equal) and
     * commandOf returns the INTERNAL key; PN maps entity -> public. The real defs have equal names, so a temp def is the only way.
     */
    @Test
    void generatedCode_usesThePublicNameAndKeepsTheInternalNameAsHiddenAlias() throws Exception {
        String def = "commands\n{\ngroup(g, \"G\")\n{\n"
            + "command(aaa)\n{\nlane(read)\nclass(AaaCommand)\npublic_name(zz_pub)\nalias(zz_al)\nmcp_tool(true)\ndescription(\"Does A\")\n"
            + "first_argument(q, string, true, \"\", \"query\")\n}\n"
            + "command(bbb)\n{\nlane(read)\nclass(BbbCommand)\npublic_name(bbb)\nmcp_tool(true)\ndescription(\"Does B\")\n}\n}\n}\n";
        Map<String, String> r = DocRegistryJtl.jtlRun(def, List.of("commands", "mcp_tools", "public_names"),
            List.of("src/lynxindex/commands/AaaCommand.java", "src/lynxindex/commands/BbbCommand.java",
                "src/lynxindex/McpToolRegistrar.java", "src/lynxindex/PN.java"));
        assertEquals("", r.get("out"), "JTL failed");
        String aaa = r.get("src/lynxindex/commands/AaaCommand.java");
        assertTrue(aaa.contains("super(\"zz_pub\", \"Does A\");"), aaa);
        assertTrue(aaa.contains("public String getInternalName() {\n        return \"aaa\";"), aaa);
        assertTrue(aaa.contains("java.util.List.of(\"zz_al\")"), "getAliases lists the visible alias only:\n" + aaa);
        assertFalse(aaa.contains("List.of(\"aaa\"") || aaa.contains(", \"aaa\")"), "the internal name is not in getAliases()");
        String bbb = r.get("src/lynxindex/commands/BbbCommand.java");
        assertTrue(bbb.contains("super(\"bbb\", \"Does B\");") && bbb.contains("return \"bbb\";"), bbb);
        String reg = r.get("src/lynxindex/McpToolRegistrar.java");
        assertTrue(reg.contains("tools.add(tool(mapper, \"zz_pub\", \"zz_pub(q) Does A\""), "tool name and signature use the public name:\n" + reg);
        assertFalse(reg.contains("tool(mapper, \"aaa\""), reg);
        assertTrue(reg.contains("case \"zz_pub\", \"aaa\", \"zz_al\" -> \"aaa\";"), "commandOf: all names -> internal key:\n" + reg);
        assertTrue(reg.contains("case \"zz_pub\", \"aaa\", \"zz_al\" -> {"), "extract switches take every name");
        assertTrue(reg.contains("case \"bbb\" -> \"bbb\";"), "no duplicate label when public == internal:\n" + reg);
        assertTrue(reg.contains("needs(\"zz_pub\")"), "error texts use the public name");
        String pn = r.get("src/lynxindex/PN.java");
        assertTrue(pn.contains("public static final String aaa = \"zz_pub\";"), pn);
        assertTrue(pn.indexOf("String aaa ") < pn.indexOf("String bbb "), "sorted by entity name");
    }

    /**
     * Ticket 3057: {{entity}} in mcp_description, mcp_sibling, a param description and a commands/docs text resolves to the
     * PUBLIC name (entity aaa, public zz_pub), never to the internal name.
     */
    @Test
    void namePlaceholders_resolveToThePublicNameInDefStringsAndDocs() throws Exception {
        String body = "mcp_description(\"Desc see {{aaa}}.\")\nmcp_sibling(\"Sibling {{aaa}} and {{bbb}}.\")\n"
            + "param(n, int, false, 5, \"Param text {{aaa}}\")";
        Map<String, String> r = DocRegistryJtl.jtlRun(DocRegistryJtl.nameRefDef(body), List.of("commands", "mcp_tools"),
            List.of("src/lynxindex/commands/AaaCommand.java", "src/lynxindex/McpToolRegistrar.java", "src/resources/command_help/aaa.txt"),
            Map.of("aaa.txt", "Long text: call {{aaa}} or {{bbb}}.\n"));
        assertEquals("", r.get("out"), "JTL failed");
        String reg = r.get("src/lynxindex/McpToolRegistrar.java");
        assertTrue(reg.contains("Desc see zz_pub."), "mcp_description:\n" + reg);
        assertTrue(reg.contains("Sibling zz_pub and bbb."), "mcp_sibling:\n" + reg);
        assertTrue(reg.contains("Param text zz_pub"), "param description:\n" + reg);
        String cmd = r.get("src/lynxindex/commands/AaaCommand.java");
        // ticket 3160: the resolved text is the resource file command_help/<entity>.txt (public names), not a literal in the class
        String help = r.get("src/resources/command_help/aaa.txt");
        assertEquals("Long text: call zz_pub or bbb.\n", help, "commands/docs text as resource");
        assertFalse(cmd.contains("Long text") || cmd.contains("getExtendedHelp"), "no help literal or override in the class:\n" + cmd);
        assertFalse(reg.contains("{{") || cmd.contains("{{") || help.contains("{{"), "no placeholder is left");
    }

    /** Ticket 3057: an unknown entity or a stray "{{" / "}}" fails the generation and the message names the command (or doc file). */
    @Test
    void namePlaceholders_unknownEntityAndStrayBracesFailAndNameTheCommand() throws Exception {
        String unknown = DocRegistryJtl.jtlRun(DocRegistryJtl.nameRefDef("mcp_sibling(\"Use {{find_filez}}.\")"), List.of("mcp_tools"), List.of()).get("out");
        assertTrue(unknown.contains("In command(aaa) mcp_sibling") && unknown.contains("{{find_filez}} names no command(find_filez)"), unknown);
        String stray = DocRegistryJtl.jtlRun(DocRegistryJtl.nameRefDef("mcp_sibling(\"Open {{ brace\")"), List.of("mcp_tools"), List.of()).get("out");
        assertTrue(stray.contains("In command(aaa) mcp_sibling") && stray.contains("stray"), stray);
        String strayClose = DocRegistryJtl.jtlRun(DocRegistryJtl.nameRefDef("param(n, int, false, 5, \"x }} y\")"), List.of("mcp_tools"), List.of()).get("out");
        assertTrue(strayClose.contains("In command(aaa) param") && strayClose.contains("stray"), strayClose);
        String doc = DocRegistryJtl.jtlRun(DocRegistryJtl.nameRefDef(""), List.of("commands"), List.of(), Map.of("aaa.txt", "Text {{nope}}.\n")).get("out");
        assertTrue(doc.contains("commands/docs/aaa.txt") && doc.contains("{{nope}} names no command(nope)"), doc);
    }

    /**
     * Ticket 3058: every file under docs/src/ is a template (<target>.md.tmpl) generated by commands/text_docs.jtl to the target path
     * ({{entity}} -> public name). Runs the template on the current defs in a temp project and fails when a checked-in
     * output differs from its source. Fix: edit docs/src/<path>.tmpl (not the output), then ./run.sh generate.
     */
    @Test
    void textDocs_areUpToDateWithTheirSources() throws Exception {
        Path root = Path.of("").toAbsolutePath();
        Path jtl = root.resolve("external/jtl/build/jtl.sh");
        assertTrue(Files.isRegularFile(jtl), "JTL not found at " + jtl + " (./run.sh prepare-repo)");
        Path tmp = Files.createTempDirectory("text_docs_fresh");
        try {
            Files.createDirectories(tmp.resolve("commands"));
            Files.createDirectories(tmp.resolve("build/generated"));
            for (String f : List.of("mcp_tools.jtl", "mcp_tools.jtl_header", "text_docs.jtl")) {
                Files.copy(root.resolve("commands").resolve(f), tmp.resolve("commands").resolve(f));
            }
            List<Path> sources;
            try (Stream<Path> w = Files.walk(root.resolve("docs/src"))) {
                sources = w.filter(Files::isRegularFile).filter(p -> !p.getFileName().toString().startsWith(".")).sorted().toList();   // same rule as text_docs.jtl
            }
            assertFalse(sources.isEmpty(), "no sources under docs/src");
            for (Path src : sources) assertTrue(src.toString().endsWith(".md.tmpl"), "a doc template must be named <target>.md.tmpl: " + src);
            for (Path src : sources) {
                String srcRel = root.resolve("docs/src").relativize(src).toString();
                Path dst = tmp.resolve("docs/src").resolve(srcRel);
                Files.createDirectories(dst.getParent());
                Files.copy(src, dst);
                Files.createDirectories(tmp.resolve(srcRel.substring(0, srcRel.length() - ".tmpl".length())).getParent());
            }
            StringBuilder def = new StringBuilder("commands\n{\n");   // same merge as merge_command_groups in scripts/run_generate.sh
            try (Stream<Path> s = Files.list(root.resolve("commands/groups"))) {
                for (Path g : s.filter(p -> p.toString().endsWith(".def")).sorted().toList()) def.append(Files.readString(g)).append('\n');
            }
            Files.writeString(tmp.resolve("build/generated/commands.def"), def.append("}\n").toString());
            Files.createDirectories(tmp.resolve("src/lynxindex"));
            Files.copy(root.resolve("src/lynxindex/LynxIndexCLI.java"), tmp.resolve("src/lynxindex/LynxIndexCLI.java"));   // SKILL.md version line
            Files.writeString(tmp.resolve("p.jtlp"), "lynx_index\n{\n" + DocRegistryJtl.template("mcp_tools") + DocRegistryJtl.template("text_docs") + "}\n");
            Process proc = new ProcessBuilder(jtl.toString(), tmp.resolve("p.jtlp").toString())
                .directory(tmp.toFile()).redirectErrorStream(true).start();
            String out = new String(proc.getInputStream().readAllBytes());
            assertTrue(proc.waitFor() == 0 && !out.contains("Exception") && !out.contains("Compilation failed"), "JTL failed:\n" + out);
            List<String> stale = new ArrayList<>();
            for (Path src : sources) {
                String rel = root.resolve("docs/src").relativize(src).toString().replaceFirst("\\.tmpl$", "");
                if (!java.util.Arrays.equals(Files.readAllBytes(tmp.resolve(rel)), Files.readAllBytes(root.resolve(rel)))) stale.add(rel);
            }
            assertTrue(stale.isEmpty(), "generated docs differ from their sources: " + stale
                + " -- edit docs/src/<path>.tmpl, not the file itself, then run ./run.sh generate and commit both");
        } finally {
            try (Stream<Path> w = Files.walk(tmp)) {
                w.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
            }
        }
    }

    /**
     * A template may start with "// @file_purpose" / "// @keywords" comment lines (read by context.py); they are not part of the output.
     * Only those leading lines are stripped: a "//" line in the body (code block) stays.
     */
    @Test
    void textDocs_leadingAtCommentHeaderIsStripped_bodyCommentsStay() throws Exception {
        String tmpl = "// @file_purpose Template of doc.md.\n// @keywords doc\n# Title {{aaa}}\n\n```\n// @file_purpose in a code block\n// plain comment\n```\n";
        String out = runTextDocs(Map.of("doc.md.tmpl", tmpl));
        assertTrue(out.startsWith("OK"), out);
        assertEquals("# Title zz_pub\n\n```\n// @file_purpose in a code block\n// plain comment\n```\n", out.substring(2), "header stripped, body kept");
        String onlyHeader = runTextDocs(Map.of("doc.md.tmpl", "// @file_purpose x\n"));
        assertFalse(onlyHeader.startsWith("OK"), onlyHeader);
        assertTrue(onlyHeader.contains("needs content after its // @ header"), onlyHeader);
        String noNewline = runTextDocs(Map.of("doc.md.tmpl", "// @file_purpose x\n# T"));
        assertFalse(noNewline.startsWith("OK"), noNewline);
    }

    /** Runs text_docs.jtl in a temp project with the given docs/src files; returns "OK" + content of doc.md, or the JTL output. */    private static String runTextDocs(Map<String, String> srcFiles) throws Exception {
        Path root = Path.of("").toAbsolutePath();
        Path jtl = root.resolve("external/jtl/build/jtl.sh");
        assertTrue(Files.isRegularFile(jtl), "JTL not found at " + jtl + " (./run.sh prepare-repo)");
        Path tmp = Files.createTempDirectory("text_docs_side");
        try {
            Files.createDirectories(tmp.resolve("commands"));
            Files.createDirectories(tmp.resolve("build/generated"));
            Files.createDirectories(tmp.resolve("docs/src"));
            Files.createDirectories(tmp.resolve("src/lynxindex"));
            for (String f : List.of("mcp_tools.jtl", "mcp_tools.jtl_header", "text_docs.jtl")) {
                Files.copy(root.resolve("commands").resolve(f), tmp.resolve("commands").resolve(f));
            }
            for (Map.Entry<String, String> e : srcFiles.entrySet()) Files.writeString(tmp.resolve("docs/src").resolve(e.getKey()), e.getValue());
            Files.copy(root.resolve("src/lynxindex/LynxIndexCLI.java"), tmp.resolve("src/lynxindex/LynxIndexCLI.java"));
            Files.writeString(tmp.resolve("build/generated/commands.def"), DocRegistryJtl.nameRefDef(""));
            Files.writeString(tmp.resolve("p.jtlp"), "lynx_index\n{\n" + DocRegistryJtl.template("mcp_tools") + DocRegistryJtl.template("text_docs") + "}\n");
            Process proc = new ProcessBuilder(jtl.toString(), tmp.resolve("p.jtlp").toString())
                .directory(tmp.toFile()).redirectErrorStream(true).start();
            String out = new String(proc.getInputStream().readAllBytes());
            int code = proc.waitFor();
            Path doc = tmp.resolve("doc.md");
            if (code == 0 && !out.contains("Exception") && Files.isRegularFile(doc)) return "OK" + Files.readString(doc);
            return out;
        } finally {
            try (Stream<Path> w = Files.walk(tmp)) {
                w.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
            }
        }
    }
}
