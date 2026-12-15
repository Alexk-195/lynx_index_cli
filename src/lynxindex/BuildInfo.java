// @file_purpose Build identity (version, git revision, build date) read from the jar manifest stamped by run.sh package; absent when running from build/
// @keywords BuildInfo manifest Implementation-Version Build-Revision Build-Date jar package version unknown fromManifest current describe
package lynxindex;

import java.io.IOException;
import java.io.InputStream;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.jar.Attributes;
import java.util.jar.JarFile;
import java.util.jar.Manifest;

/**
 * Build data of the packaged jar (ticket 2890). {@code run.sh package} writes {@code Implementation-Version},
 * {@code Build-Revision} and {@code Build-Date} into the jar manifest; running from {@code build/} has none,
 * then {@link #present()} is false and callers fall back to {@link LynxIndexCLI#VERSION}.
 *
 * @param version  manifest {@code Implementation-Version}, or null when absent
 * @param revision manifest {@code Build-Revision} (git short hash, {@code -dirty} suffix, or {@code unknown}), or null
 * @param date     manifest {@code Build-Date} (UTC, ISO 8601, or {@code unknown}), or null
 */
public record BuildInfo(String version, String revision, String date) {

    /** No manifest data. */
    public static final BuildInfo NONE = new BuildInfo(null, null, null);

    private static volatile BuildInfo current;

    /** True when the manifest carried any build entry. */
    public boolean present() {
        return version != null || revision != null || date != null;
    }

    /** Second line of the {@code version} output, e.g. {@code build 1a2b3c4 2026-11-26T10:00:00Z}; null when not present. */
    public String describe() {
        if (revision == null && date == null) return null;
        return "build " + (revision == null ? "unknown" : revision) + " " + (date == null ? "unknown" : date);
    }

    /** Parses manifest bytes; a null stream or unreadable manifest gives {@link #NONE}. Blank values count as absent. */
    public static BuildInfo parse(InputStream manifest) {
        if (manifest == null) return NONE;
        try {
            return fromManifest(new Manifest(manifest));
        } catch (IOException e) {
            return NONE;
        }
    }

    /** Reads the three build attributes from a manifest. */
    public static BuildInfo fromManifest(Manifest mf) {
        if (mf == null) return NONE;
        Attributes a = mf.getMainAttributes();
        return new BuildInfo(value(a, "Implementation-Version"), value(a, "Build-Revision"), value(a, "Build-Date"));
    }

    private static String value(Attributes a, String name) {
        String v = a.getValue(name);
        return v == null || v.isBlank() ? null : v.trim();
    }

    /** Build info of the jar this class was loaded from; {@link #NONE} when loaded from a directory (build/). Cached. */
    public static BuildInfo current() {
        BuildInfo c = current;
        if (c == null) {
            c = readOwnJar();
            current = c;
        }
        return c;
    }

    private static BuildInfo readOwnJar() {
        try {
            var src = BuildInfo.class.getProtectionDomain().getCodeSource();
            if (src == null || src.getLocation() == null) return NONE;
            Path p = Paths.get(src.getLocation().toURI());
            if (!Files.isRegularFile(p)) return NONE;
            try (JarFile jar = new JarFile(p.toFile())) {
                return fromManifest(jar.getManifest());
            }
        } catch (IOException | URISyntaxException | RuntimeException e) {
            return NONE;
        }
    }
}
