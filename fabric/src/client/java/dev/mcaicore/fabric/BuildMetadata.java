package dev.mcaicore.fabric;

import java.io.IOException;
import java.io.InputStream;
import java.util.Properties;

/** Build-time Git revision and build fingerprint loaded from {@code /mcaicore-build.properties}. */
final class BuildMetadata {
    private static final String GIT_REVISION;
    private static final String GIT_COMMIT;
    private static final String BUILD_HASH;

    static {
        Properties props = new Properties();
        try (InputStream in = BuildMetadata.class.getResourceAsStream("/mcaicore-build.properties")) {
            if (in != null) props.load(in);
        } catch (IOException ignored) { }
        GIT_REVISION = clean(props.getProperty("git.revision"), "unknown");
        GIT_COMMIT = clean(props.getProperty("git.commit"), "unknown");
        BUILD_HASH = clean(props.getProperty("build.hash"), "unknown");
    }

    private BuildMetadata() {}

    static String gitRevision() { return GIT_REVISION; }
    static String gitCommit() { return GIT_COMMIT; }
    static String buildHash() { return BUILD_HASH; }

    private static String clean(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value.strip();
    }
}
