// @file_purpose MCP Skills extension provider: serves the bundled lynx-search skill as skill:// resources with front matter and a SHA-256 manifest
// @keywords io.modelcontextprotocol/skills SEP-2640 skills/list skills/get resources/read resources/list skill:// SKILL.md frontmatter manifest digest sha256 size ttlMs cacheScope references/reports.md
package lynxindex;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * The skills this server publishes through the MCP Skills extension ({@value #EXTENSION_ID}, ticket 2870).
 *
 * <p>Initial set: {@code lynx-search} at {@code skill://lynx-search/SKILL.md} with the supporting file
 * {@code skill://lynx-search/references/reports.md} (the report-writing guide). The bytes come from
 * {@link BundledResources}, the same source {@code help --skill true} / {@code help --reports true} print, and are
 * loaded once per process (the bundled resources are immutable within a build). Digest and size of each manifest
 * entry are computed from exactly the bytes {@code resources/read} returns.
 *
 * <p>Only URIs listed in a manifest are readable; lookups are exact string matches, so traversal forms
 * ({@code ..}, percent-encoding, other schemes) never reach a file. Nothing is read from user-supplied paths.
 */
public final class McpSkills {

    /** Extension identifier declared in the capabilities. */
    public static final String EXTENSION_ID = "io.modelcontextprotocol/skills";
    /** URI scheme of the served skill files. */
    public static final String SCHEME = "skill://";
    /** Spec limit: resources per skill. */
    public static final int MAX_FILES = 512;
    /** Spec limit: total bytes per skill (16 MiB). */
    public static final long MAX_BYTES = 16L * 1024 * 1024;

    private static final Pattern NAME_RULE = Pattern.compile("[a-z0-9]+(-[a-z0-9]+)*");

    /** One served file of a skill; {@link #bytes} are exactly what {@code resources/read} returns. */
    public record SkillFile(String uri, String name, String mimeType, byte[] bytes, String digest) {
        public int size() {
            return bytes.length;
        }

        /** The bytes as UTF-8 text (validated on load, so re-encoding gives the same bytes). */
        public String text() {
            return new String(bytes, StandardCharsets.UTF_8);
        }
    }

    /** One skill: URI of its SKILL.md, verbatim front matter and the complete file manifest (SKILL.md first). */
    public record Skill(String uri, Map<String, Object> frontmatter, List<SkillFile> files) {
    }

    /** Thrown for a request that names no served skill or file (JSON-RPC -32602). */
    public static final class InvalidParamsException extends Exception {
        public InvalidParamsException(String message) {
            super(message);
        }
    }

    private static volatile McpSkills instance;

    private final List<Skill> skills;
    private final Map<String, Skill> skillsByUri = new LinkedHashMap<>();
    private final Map<String, SkillFile> filesByUri = new LinkedHashMap<>();

    /** Builds the provider from already-validated skills. */
    McpSkills(List<Skill> skills) {
        this.skills = List.copyOf(skills);
        for (Skill s : this.skills) {
            skillsByUri.put(s.uri(), s);
            for (SkillFile f : s.files()) filesByUri.put(f.uri(), f);
        }
    }

    /**
     * The process-wide provider over the bundled skills, loaded on first use. A failed load is not cached.
     *
     * @throws IOException when a bundled file is missing
     */
    public static McpSkills get() throws IOException {
        McpSkills s = instance;
        if (s == null) {
            synchronized (McpSkills.class) {
                s = instance;
                if (s == null) {
                    Map<String, byte[]> files = new LinkedHashMap<>();
                    files.put("SKILL.md", BundledResources.skill());
                    files.put("references/reports.md", BundledResources.reportsGuide());
                    s = new McpSkills(List.of(buildSkill("lynx-search", files)));
                    instance = s;
                }
            }
        }
        return s;
    }

    // =========================================================================
    // Building and validation
    // =========================================================================

    /**
     * Builds one skill entry from its files ({@code relative path -> bytes}, {@code SKILL.md} required).
     * Enforces the spec rules: front matter with {@code name} and {@code description}, {@code name} equal to the last
     * segment of {@code skillPath} and valid by the Agent Skills naming rule, UTF-8 text, and the per-skill limits.
     *
     * @throws IllegalStateException when a rule is violated (a build error, not a request error)
     */
    public static Skill buildSkill(String skillPath, Map<String, byte[]> files) {
        byte[] skillMd = files.get("SKILL.md");
        if (skillMd == null) throw new IllegalStateException("skill " + skillPath + " has no SKILL.md");
        Map<String, Object> fm = parseFrontmatter(decodeUtf8(skillPath + "/SKILL.md", skillMd));
        Object name = fm.get("name");
        if (!(name instanceof String) || ((String) name).isEmpty())
            throw new IllegalStateException(skillPath + "/SKILL.md: front matter has no name");
        if (!(fm.get("description") instanceof String))
            throw new IllegalStateException(skillPath + "/SKILL.md: front matter has no description");
        String last = skillPath.substring(skillPath.lastIndexOf('/') + 1);
        if (!last.equals(name))
            throw new IllegalStateException("skill name '" + name + "' differs from its folder '" + last + "'");
        if (((String) name).length() > 64 || !NAME_RULE.matcher((String) name).matches())
            throw new IllegalStateException("skill name '" + name + "' breaks the naming rule (a-z, 0-9, single hyphens, max 64)");
        if (files.size() > MAX_FILES)
            throw new IllegalStateException("skill " + skillPath + " has more than " + MAX_FILES + " files");

        String root = SCHEME + skillPath + "/";
        List<SkillFile> list = new ArrayList<>();
        long total = 0;
        list.add(file(root, "SKILL.md", (String) name, skillMd));
        total += skillMd.length;
        for (Map.Entry<String, byte[]> e : files.entrySet()) {
            if (e.getKey().equals("SKILL.md")) continue;
            String rel = e.getKey();
            if (rel.startsWith("/") || rel.contains("..") || rel.contains("\\") || rel.endsWith("/"))
                throw new IllegalStateException("bad skill file path: " + rel);
            decodeUtf8(skillPath + "/" + rel, e.getValue());
            list.add(file(root, rel, rel.substring(rel.lastIndexOf('/') + 1), e.getValue()));
            total += e.getValue().length;
        }
        if (total > MAX_BYTES)
            throw new IllegalStateException("skill " + skillPath + " exceeds " + MAX_BYTES + " bytes");
        return new Skill(root + "SKILL.md", Collections.unmodifiableMap(fm), List.copyOf(list));
    }

    private static SkillFile file(String root, String rel, String name, byte[] bytes) {
        return new SkillFile(root + rel, name, mimeType(rel), bytes.clone(), digest(bytes));
    }

    static String mimeType(String path) {
        return path.endsWith(".md") ? "text/markdown" : "text/plain";
    }

    /** {@code sha256:<64 lowercase hex>} of the raw bytes. */
    public static String digest(byte[] bytes) {
        try {
            return "sha256:" + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }

    private static String decodeUtf8(String what, byte[] bytes) {
        try {
            return StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException e) {
            throw new IllegalStateException(what + " is not valid UTF-8");
        }
    }

    /**
     * Parses the YAML front matter of a SKILL.md into a map, keys in file order. Supports what a skill front matter
     * holds: flat {@code key: value} lines with plain, single- or double-quoted scalars; {@code true}/{@code false}
     * become booleans, integers become numbers, everything else stays a string (as YAML reads it). Nested maps,
     * lists and block scalars are rejected so a front matter this parser cannot render verbatim never ships.
     *
     * @throws IllegalStateException when there is no front matter or it uses an unsupported construct
     */
    public static Map<String, Object> parseFrontmatter(String text) {
        String t = text.replace("\r\n", "\n");
        if (!t.startsWith("---\n")) throw new IllegalStateException("SKILL.md does not start with YAML front matter");
        int end = t.indexOf("\n---\n", 3);
        if (end < 0 && t.endsWith("\n---")) end = t.length() - 4;
        if (end < 0) throw new IllegalStateException("SKILL.md front matter is not closed by ---");
        Map<String, Object> out = new LinkedHashMap<>();
        for (String line : t.substring(4, end + 1).split("\n")) {
            if (line.isBlank() || line.startsWith("#")) continue;
            if (Character.isWhitespace(line.charAt(0)) || line.startsWith("- "))
                throw new IllegalStateException("unsupported front matter line (nested value): " + line);
            int colon = line.indexOf(':');
            if (colon <= 0 || (colon + 1 < line.length() && line.charAt(colon + 1) != ' '))
                throw new IllegalStateException("unsupported front matter line: " + line);
            String key = line.substring(0, colon).trim();
            String raw = line.substring(colon + 1).trim();
            if (out.containsKey(key)) throw new IllegalStateException("duplicate front matter key: " + key);
            out.put(key, scalar(raw, line));
        }
        return out;
    }

    private static Object scalar(String raw, String line) {
        if (raw.isEmpty()) throw new IllegalStateException("unsupported front matter line (empty or nested value): " + line);
        if (raw.startsWith("'")) {
            if (raw.length() < 2 || !raw.endsWith("'")) throw new IllegalStateException("unclosed quote: " + line);
            return raw.substring(1, raw.length() - 1).replace("''", "'");
        }
        if (raw.startsWith("\"")) {
            if (raw.length() < 2 || !raw.endsWith("\"")) throw new IllegalStateException("unclosed quote: " + line);
            String body = raw.substring(1, raw.length() - 1);
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < body.length(); i++) {
                char c = body.charAt(i);
                if (c == '\\' && i + 1 < body.length()) {
                    char n = body.charAt(++i);
                    switch (n) {
                        case 'n' -> sb.append('\n');
                        case 't' -> sb.append('\t');
                        case '"', '\\', '/' -> sb.append(n);
                        default -> throw new IllegalStateException("unsupported escape in front matter: " + line);
                    }
                } else {
                    sb.append(c);
                }
            }
            return sb.toString();
        }
        char first = raw.charAt(0);
        if ("[{|>&*!%@`".indexOf(first) >= 0)
            throw new IllegalStateException("unsupported front matter value: " + line);
        int comment = raw.indexOf(" #");
        if (comment >= 0) raw = raw.substring(0, comment).trim();
        if (raw.contains(": ")) throw new IllegalStateException("unsupported front matter value (': ' inside): " + line);
        if (raw.equals("true")) return Boolean.TRUE;
        if (raw.equals("false")) return Boolean.FALSE;
        if (raw.matches("-?(0|[1-9][0-9]{0,17})")) return Long.parseLong(raw);
        return raw;
    }

    // =========================================================================
    // Lookups
    // =========================================================================

    public List<Skill> skills() {
        return skills;
    }

    /** The skill whose SKILL.md has this URI, or {@code null}. */
    public Skill skill(String uri) {
        return uri == null ? null : skillsByUri.get(uri);
    }

    /** The served file with this URI, or {@code null}. Exact match only. */
    public SkillFile file(String uri) {
        return uri == null ? null : filesByUri.get(uri);
    }

    // =========================================================================
    // Method results (JSON)
    // =========================================================================

    /** {@code skills/list}: every skill entry, one page (no cursor is ever issued, so any cursor is invalid). */
    public ObjectNode listSkills(ObjectMapper m, String cursor, long ttlMs) throws InvalidParamsException {
        if (cursor != null) throw new InvalidParamsException("Invalid cursor");
        ObjectNode r = complete(m);
        ArrayNode arr = r.putArray("skills");
        for (Skill s : skills) arr.add(entry(m, s));
        return cacheable(r, ttlMs);
    }

    /** {@code skills/get}: the entry of the skill whose SKILL.md is {@code uri}. */
    public ObjectNode getSkill(ObjectMapper m, String uri, long ttlMs) throws InvalidParamsException {
        Skill s = skill(uri);
        if (s == null) throw new InvalidParamsException("No skill is served at " + shorten(uri));
        ObjectNode r = complete(m);
        r.set("skill", entry(m, s));
        return cacheable(r, ttlMs);
    }

    /** {@code resources/read}: the contents of one manifest file. */
    public ObjectNode readResource(ObjectMapper m, String uri, long ttlMs) throws InvalidParamsException {
        SkillFile f = file(uri);
        if (f == null) throw new InvalidParamsException("Resource not found: " + shorten(uri));
        ObjectNode r = complete(m);
        ObjectNode c = r.putArray("contents").addObject();
        c.put("uri", f.uri());
        c.put("mimeType", f.mimeType());
        c.put("text", f.text());
        return cacheable(r, ttlMs);
    }

    /** {@code resources/list}: every served file as a plain resource (SKILL.md carries name and description). */
    public ObjectNode listResources(ObjectMapper m, String cursor, long ttlMs) throws InvalidParamsException {
        if (cursor != null) throw new InvalidParamsException("Invalid cursor");
        ObjectNode r = complete(m);
        ArrayNode arr = r.putArray("resources");
        for (Skill s : skills) {
            for (SkillFile f : s.files()) {
                ObjectNode o = arr.addObject();
                o.put("uri", f.uri());
                o.put("name", f.name());
                if (f.uri().equals(s.uri())) o.put("description", String.valueOf(s.frontmatter().get("description")));
                o.put("mimeType", f.mimeType());
                o.put("size", f.size());
            }
        }
        return cacheable(r, ttlMs);
    }

    /** {@code resources/templates/list}: no templates. */
    public ObjectNode listResourceTemplates(ObjectMapper m, String cursor, long ttlMs) throws InvalidParamsException {
        if (cursor != null) throw new InvalidParamsException("Invalid cursor");
        ObjectNode r = complete(m);
        r.putArray("resourceTemplates");
        return cacheable(r, ttlMs);
    }

    private static ObjectNode entry(ObjectMapper m, Skill s) {
        ObjectNode e = m.createObjectNode();
        e.put("uri", s.uri());
        e.set("frontmatter", m.valueToTree(s.frontmatter()));
        ArrayNode res = e.putArray("resources");
        for (SkillFile f : s.files()) {
            ObjectNode o = res.addObject();
            o.put("uri", f.uri());
            o.put("digest", f.digest());
            o.put("size", f.size());
        }
        return e;
    }

    private static ObjectNode complete(ObjectMapper m) {
        ObjectNode r = m.createObjectNode();
        r.put("resultType", "complete");
        return r;
    }

    private static ObjectNode cacheable(ObjectNode r, long ttlMs) {
        r.put("ttlMs", ttlMs);
        r.put("cacheScope", "public");
        return r;
    }

    private static String shorten(String uri) {
        if (uri == null) return "(missing uri)";
        return uri.length() > 200 ? uri.substring(0, 200) + "..." : uri;
    }
}
