// @file_purpose Tests that LICENSE holds the decided BSL 1.1 parameters and the unmodified official terms, and that THIRD_PARTY_NOTICES.md and the vendored licence files cover every shipped library (ticket 2900).
// @keywords LicenseFilesTest BUSL-1.1 Business Source License LICENSE THIRD_PARTY_NOTICES.md Additional Use Grant Change Date Change License cortexit.de sha256 terms MariaDB tree-sitter licenses THIRD_PARTY_FILES
import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import lynxindex.LynxIndexCLI;
import org.junit.jupiter.api.Test;

/**
 * No Meilisearch and no package build needed; reads the files of the repository (test working directory = repository root).
 *
 * <p>Official text: the SPDX list text of BUSL-1.1 (https://spdx.org/licenses/BUSL-1.1.html, raw
 * https://raw.githubusercontent.com/spdx/license-list-data/main/text/BUSL-1.1.txt, sha256 d90560217049db1d6020ec7cf482da4198bfa372dffd22270ba08fd8088cd93b,
 * fetched 2026-11-26), which is also the wording of MariaDB's own LICENSE files and of HashiCorp's. https://mariadb.com/bsl11/ renders the covenants
 * 2 to 4 as one merged sentence and glues two paragraphs, so it is not used for the hash. The check compares the whitespace-normalised text, so line
 * wrapping is free. The Notice section (which the SPDX text lacks) follows the Terms and is checked separately.
 */
class LicenseFilesTest {
    /** sha256 of the whitespace-normalised SPDX text from the heading "Terms" to the end of the Covenants (SPDX raw URL above, 2026-11-26). */
    private static final String OFFICIAL_TERMS_SHA256 = "504949d2b3f3a4589d32644a6996c4b75d6b83d11a1ab47ee26052b429c5ef41";

    /** The version that first ships the LICENSE (owner decision, ticket 2900); it does not follow LynxIndexCLI.VERSION, older versions are not relicensed. */
    private static final String LICENSED_FROM_VERSION = "8.2.2";

    private static final String COPYRIGHT_LINE =
            "License text copyright © 2017 MariaDB Corporation Ab, All Rights Reserved.";
    private static final String TRADEMARK_LINE = "\"Business Source License\" is a trademark of MariaDB Corporation Ab.";
    private static final String NOTICE_PARAGRAPH = "The Business Source License (this document, or the “License”) is not an Open Source "
            + "license. However, the Licensed Work will eventually be made available under an Open Source License, as stated in this License.";

    private static final String ADDITIONAL_USE_GRANT = "You may make production use of the Licensed Work, provided that such use is either "
            + "(a) private use, meaning use by a natural person for their own personal purposes that are not commercial and are not on behalf "
            + "of or for the benefit of an employer, client, company or other organisation; or (b) evaluation, meaning use by any person or "
            + "organisation solely to test and assess whether the Licensed Work meets their needs, for a period of not more than one month "
            + "(30 days) per person or organisation, which does not include use in or for an organisation's regular business operations. "
            + "Any other production use, including commercial use, use in or for an organisation's business operations, and offering the "
            + "Licensed Work or its functionality to third parties (for example as a hosted, managed or embedded service), is not covered by "
            + "this grant and requires a commercial licence from the Licensor.";

    /** sha256 of the Tree-sitter licence files (upstream LICENSE at the pinned commits, ICU licence), see external/tree-sitter/licenses/SOURCES.txt. */
    private static final String[] TREE_SITTER_LICENSE_SHA256 = {
        "tree-sitter-c-LICENSE", "2e0110e07abef7c2548b26ec9d6969775617ca539a0dc8dbeeb14d6452c711d1",
        "tree-sitter-cpp-LICENSE", "2e0110e07abef7c2548b26ec9d6969775617ca539a0dc8dbeeb14d6452c711d1",
        "tree-sitter-go-LICENSE", "2e0110e07abef7c2548b26ec9d6969775617ca539a0dc8dbeeb14d6452c711d1",
        "tree-sitter-ICU-LICENSE", "6a18c5fac70d7860b57f5b72b4e2c9a1ba6b3d2741eef7ff9767c5379364f10d",
        "tree-sitter-java-LICENSE", "52ed137b039cd9c46409bc22e89938af911c95b157feae2d040b51e6084369a7",
        "tree-sitter-javascript-LICENSE", "2e0110e07abef7c2548b26ec9d6969775617ca539a0dc8dbeeb14d6452c711d1",
        "tree-sitter-kotlin-LICENSE", "948495f61768f7de26bcc61113d8cd95f50bbc15adb678c28c941c6c8fcd5903",
        "tree-sitter-LICENSE", "c5cfb43042b6b72045f4ba997834d0a7786d2793d91680868b5815b39f14fc78",
        "tree-sitter-python-LICENSE", "d724405ce238a22c0d35769c5a36b386ad5958192efe8bbb304fb2896254575f",
        "tree-sitter-rust-LICENSE", "31d5b6f4243d5c7c6e1c4ebbbb9f6407bd1457a08bcc4f706521710341acba36",
        "tree-sitter-typescript-LICENSE", "49bf33cf78ef5897e4e161ce1517df7de1ae5042a65b6bcfd44401e0fc606559",
    };

    private static String read(String file) throws Exception {
        return Files.readString(Path.of(file), StandardCharsets.UTF_8);
    }

    private static String normalise(String s) {
        return s.replaceAll("\\s+", " ").trim();
    }

    private static String sha256(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    /** Value of a Parameters entry: the text after "Label:" up to the next entry label or the blank line, whitespace-normalised. */
    private static String parameter(String license, String label) {
        String params = license.substring(license.indexOf("Parameters"), license.indexOf("For information about alternative licensing"));
        Matcher m = Pattern.compile("(?s)^" + Pattern.quote(label) + ":\\s*(.*?)(?=^[A-Z][A-Za-z ]*:\\s|\\z)", Pattern.MULTILINE).matcher(params.substring(params.indexOf(label)));
        assertTrue(m.find(), "parameter " + label);
        return normalise(m.group(1));
    }

    @Test
    void license_startsWithBusinessSourceLicense11() throws Exception {
        assertTrue(read("LICENSE").startsWith("Business Source License 1.1\n"));
    }

    @Test
    void license_hasTheDecidedParameters() throws Exception {
        String license = read("LICENSE");
        assertEquals("cortexit.de", parameter(license, "Licensor"));
        String work = parameter(license, "Licensed Work");
        Matcher v = Pattern.compile("^lynx_index version (\\d+\\.\\d+\\.\\d+) or later\\. The Licensed Work is \\(c\\) 2026 cortexit\\.de\\.$").matcher(work);
        assertTrue(v.matches(), "Licensed Work line: " + work);
        assertEquals(LICENSED_FROM_VERSION, v.group(1), "Licensed Work version is fixed by the owner decision");
        assertTrue(compareVersions(LICENSED_FROM_VERSION, LynxIndexCLI.VERSION) <= 0, "the current version must not be older than the licensed-from version");
        assertEquals(ADDITIONAL_USE_GRANT, parameter(license, "Additional Use Grant"));
        assertEquals("Four years from the date the specific version of the Licensed Work is first publicly distributed under this License.",
                parameter(license, "Change Date"));
        assertEquals("Apache License, Version 2.0", parameter(license, "Change License"));
        assertTrue(normalise(license).contains(
                "For information about alternative licensing arrangements for the Licensed Work, please contact: https://cortexit.de"));
    }

    private static int compareVersions(String a, String b) {
        String[] x = a.split("\\."), y = b.split("\\.");
        for (int i = 0; i < 3; i++) {
            int c = Integer.compare(Integer.parseInt(x[i]), Integer.parseInt(y[i]));
            if (c != 0) {
                return c;
            }
        }
        return 0;
    }

    @Test
    void license_termsAreTheUnmodifiedOfficialText() throws Exception {
        String license = read("LICENSE");
        int terms = license.indexOf("\nTerms\n");
        int notice = license.indexOf("\nNotice\n");
        assertTrue(terms > 0 && notice > terms, "headings Terms and Notice");
        String between = license.substring(terms + 1, notice);
        assertEquals(OFFICIAL_TERMS_SHA256, sha256(normalise(between).getBytes(StandardCharsets.UTF_8)),
                "the text from 'Terms' to 'Notice' differs from the official BSL 1.1 text (SPDX BUSL-1.1)");
        assertTrue(between.contains("\n2. To either:") && between.contains("\n3. To specify a Change Date.") && between.contains("\n4. Not to modify"),
                "covenants are numbered 1 to 4 as in the SPDX text");
    }

    @Test
    void license_hasNoticeAndMariaDbLinesVerbatim() throws Exception {
        String license = read("LICENSE");
        List<String> lines = license.lines().toList();
        assertTrue(lines.contains(COPYRIGHT_LINE), "MariaDB licence-text copyright line");
        assertTrue(lines.contains(TRADEMARK_LINE), "MariaDB trademark line");
        assertTrue(normalise(license).contains(NOTICE_PARAGRAPH), "Notice paragraph");
    }

    /** Entries of scripts/lib/third_party_files.txt (the data file of run.sh THIRD_PARTY_FILES) as {name, source relative to external/}. */
    private static List<String[]> thirdPartyFiles() throws Exception {
        List<String[]> out = new java.util.ArrayList<>();
        for (String line : read("scripts/lib/third_party_files.txt").split("\\R")) {
            String t = line.strip();
            if (t.isEmpty() || t.startsWith("#")) {
                continue;
            }
            int bar = t.indexOf('|');
            assertTrue(bar > 0, "entry <name>|<source> in third_party_files.txt: " + t);
            out.add(new String[] {t.substring(0, bar), t.substring(bar + 1)});
        }
        return out;
    }

    @Test
    void thirdPartyNotices_nameEveryVendoredJarAndTreeSitterLibrary() throws Exception {
        String notices = read("THIRD_PARTY_NOTICES.md");
        List<String[]> shipped = thirdPartyFiles();
        int folders = 0;
        // every folder below external/ that holds a jar (no hard-coded list): jars need a notice, a VERSIONS.txt and shipped licence files
        try (Stream<Path> dirs = Files.list(Path.of("external"))) {
            for (Path dir : dirs.filter(Files::isDirectory).sorted().toList()) {
                String folder = dir.getFileName().toString();
                List<String> jars;
                try (Stream<Path> files = Files.list(dir)) {
                    jars = files.map(p -> p.getFileName().toString()).filter(n -> n.endsWith(".jar")).sorted().toList();
                }
                if (jars.isEmpty()) {
                    continue;
                }
                folders++;
                for (String jar : jars) {
                    assertTrue(notices.contains(jar), "THIRD_PARTY_NOTICES.md does not name " + jar);
                }
                assertTrue(Files.isRegularFile(dir.resolve("VERSIONS.txt")), "external/" + folder + "/VERSIONS.txt");
                if (!folder.equals("junit-platform")) { // test runner, not shipped
                    assertTrue(shipped.stream().anyMatch(e -> e[1].startsWith(folder + "/")),
                            "no THIRD_PARTY_FILES entry for external/" + folder);
                }
            }
        }
        assertTrue(folders >= 4, "jar folders found: " + folders);
        try (Stream<Path> platforms = Files.list(Path.of("external", "tree-sitter"))) {
            for (Path p : platforms.filter(Files::isDirectory).filter(p -> Files.exists(p.resolve("MANIFEST.txt"))).toList()) {
                for (String line : Files.readAllLines(p.resolve("MANIFEST.txt"))) {
                    if (line.isBlank() || line.startsWith("#")) {
                        continue;
                    }
                    String lib = line.split("\\|")[0].trim();
                    assertTrue(notices.contains(lib), "THIRD_PARTY_NOTICES.md does not name " + lib);
                }
            }
        }
    }

    @Test
    void treeSitterLicenseFiles_haveTheRecordedSha256_andOneExistsPerPin() throws Exception {
        Map<String, String> expected = new TreeMap<>();
        for (int i = 0; i < TREE_SITTER_LICENSE_SHA256.length; i += 2) {
            expected.put(TREE_SITTER_LICENSE_SHA256[i], TREE_SITTER_LICENSE_SHA256[i + 1]);
        }
        Path dir = Path.of("external", "tree-sitter", "licenses");
        for (Map.Entry<String, String> e : expected.entrySet()) {
            assertEquals(e.getValue(), sha256(Files.readAllBytes(dir.resolve(e.getKey()))), "sha256 of " + e.getKey());
        }
        for (String line : Files.readAllLines(Path.of("external", "tree-sitter", "PINS.txt"))) {
            if (line.isBlank() || line.startsWith("#")) {
                continue;
            }
            String name = line.split("\\|")[0].trim();
            assertTrue(expected.containsKey(name + "-LICENSE"), "pin " + name + " has no licence file with a recorded sha256");
        }
        assertTrue(Files.isRegularFile(dir.resolve("SOURCES.txt")));
        String sources = read("external/tree-sitter/licenses/SOURCES.txt");
        for (Map.Entry<String, String> e : expected.entrySet()) {
            assertTrue(sources.contains(e.getKey() + " | ") && sources.contains(e.getValue()), "SOURCES.txt line for " + e.getKey());
        }
    }

    @Test
    void jacksonNoticeFiles_existPerLibrary() throws Exception {
        // jackson-core's NOTICE (1227 bytes) was lost from the fat jar when the three jars were merged (ticket 2900)
        assertEquals(1227, Files.size(Path.of("external/jackson/jackson-core-NOTICE.txt")));
        assertEquals(738, Files.size(Path.of("external/jackson/jackson-annotations-NOTICE.txt")));
        assertEquals(738, Files.size(Path.of("external/jackson/jackson-databind-NOTICE.txt")));
        assertTrue(read("external/jackson/FastDoubleParser-LICENSE-MIT.txt").startsWith("MIT License"));
    }

    /** The entries of THIRD_PARTY_FILES, asserted one by one: {name in the package, source below external/}. */
    private static final String[] THIRD_PARTY_EXPECTED = {
        "jline-LICENSE.txt", "jline/LICENSE.txt",
        "sqlite-jdbc-LICENSE.txt", "sqlite-jdbc/LICENSE.txt",
        "sqlite-jdbc-LICENSE.zentus.txt", "sqlite-jdbc/LICENSE.zentus.txt",
        "sqlite-jdbc-NOTICE.txt", "sqlite-jdbc/NOTICE.txt",
        "jackson-annotations-LICENSE.txt", "jackson/LICENSE.txt",
        "jackson-annotations-NOTICE.txt", "jackson/jackson-annotations-NOTICE.txt",
        "jackson-core-LICENSE.txt", "jackson/LICENSE.txt",
        "jackson-core-NOTICE.txt", "jackson/jackson-core-NOTICE.txt",
        "jackson-core-FastDoubleParser-NOTICE.txt", "jackson/jackson-core-FastDoubleParser-NOTICE.txt",
        "jackson-core-FastDoubleParser-LICENSE.txt", "jackson/jackson-core-FastDoubleParser-LICENSE.txt",
        "jackson-core-thirdparty-LICENSE.txt", "jackson/jackson-core-thirdparty-LICENSE.txt",
        "FastDoubleParser-LICENSE-MIT.txt", "jackson/FastDoubleParser-LICENSE-MIT.txt",
        "jackson-databind-LICENSE.txt", "jackson/LICENSE.txt",
        "jackson-databind-NOTICE.txt", "jackson/jackson-databind-NOTICE.txt",
    };

    @Test
    void runSh_thirdPartyFilesAreExactlyTheExpectedEntries_andTheirSourcesAreNotEmpty() throws Exception {
        List<String[]> actual = thirdPartyFiles();
        assertEquals(THIRD_PARTY_EXPECTED.length / 2, actual.size(), "number of THIRD_PARTY_FILES entries");
        for (int i = 0; i < THIRD_PARTY_EXPECTED.length; i += 2) {
            final String name = THIRD_PARTY_EXPECTED[i];
            final String source = THIRD_PARTY_EXPECTED[i + 1];
            assertTrue(actual.stream().anyMatch(e -> e[0].equals(name) && e[1].equals(source)), "THIRD_PARTY_FILES entry " + name + "|" + source);
            assertTrue(Files.size(Path.of("external", source)) > 0, "source of " + name + " is empty: external/" + source);
        }
    }
}
