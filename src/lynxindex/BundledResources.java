// @file_purpose Single loader of the bundled text resources (lynx-search SKILL.md, docs/reports.md, docs/help_topics.md) shared by help and the MCP skills
// @keywords classpath resource getResourceAsStream skills/lynx-search/SKILL.md docs/reports.md fallback source tree run.sh package
package lynxindex;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Loads the text files that {@code run.sh package} bundles into the jar as classpath resources: the lynx-search agent
 * skill and the report-writing guide. When the resource is not on the classpath (tests, {@code run.sh run} from the
 * source tree) the repo-relative file is read instead. {@code help --skill true}, {@code help --reports true} and the
 * MCP skills ({@link McpSkills}) all read through here, so both ways serve the same bytes (ticket 2870).
 */
public final class BundledResources {

    /** Classpath resource of the lynx-search agent skill (front-matter version stamped by run.sh package). */
    public static final String SKILL_RESOURCE = "/skills/lynx-search/SKILL.md";
    /** Repo-relative fallback of {@link #SKILL_RESOURCE}. */
    public static final String SKILL_FILE_PATH = "skills/lynx-search/SKILL.md";
    /** Classpath resource of the report-writing guide. */
    public static final String REPORTS_RESOURCE = "/docs/reports.md";
    /** Repo-relative fallback of {@link #REPORTS_RESOURCE}. */
    public static final String REPORTS_FILE_PATH = "docs/reports.md";

    /** Classpath resource of the help topics (ticket 3310). */
    public static final String HELP_TOPICS_RESOURCE = "/docs/help_topics.md";
    /** Repo-relative fallback of {@link #HELP_TOPICS_RESOURCE}. */
    public static final String HELP_TOPICS_FILE_PATH = "docs/help_topics.md";

    private BundledResources() {
    }

    /** Raw bytes of the lynx-search SKILL.md. */
    public static byte[] skill() throws IOException {
        return load(SKILL_RESOURCE, SKILL_FILE_PATH);
    }

    /** Raw bytes of the report-writing guide (docs/reports.md). */
    public static byte[] reportsGuide() throws IOException {
        return load(REPORTS_RESOURCE, REPORTS_FILE_PATH);
    }

    /** Raw bytes of the help topics file (docs/help_topics.md), one {@code ## <topic>} section per topic. */
    public static byte[] helpTopics() throws IOException {
        return load(HELP_TOPICS_RESOURCE, HELP_TOPICS_FILE_PATH);
    }

    /**
     * Raw bytes of the classpath {@code resource}, or of the repo-relative {@code filePath} when the resource is
     * not bundled.
     *
     * @throws IOException when neither exists
     */
    public static byte[] load(String resource, String filePath) throws IOException {
        try (InputStream in = BundledResources.class.getResourceAsStream(resource)) {
            if (in != null) {
                return in.readAllBytes();
            }
        }
        Path path = Path.of(filePath);
        if (!Files.isRegularFile(path)) {
            throw new IOException(filePath + " not found");
        }
        return Files.readAllBytes(path);
    }
}
