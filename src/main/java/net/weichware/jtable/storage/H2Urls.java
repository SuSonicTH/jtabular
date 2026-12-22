package net.weichware.jtable.storage;

import java.nio.file.Path;
import java.util.Locale;

/** Builds H2 JDBC URLs for jtabular files and in-memory workspaces. */
public final class H2Urls {

    public static final String MV_DB_SUFFIX = ".mv.db";

    private static final String CASE_INSENSITIVE_IDENTIFIERS = ";CASE_INSENSITIVE_IDENTIFIERS=TRUE";

    private H2Urls() {
    }

    /**
     * Strips a trailing {@code .mv.db} from an absolute physical H2 file path to get the
     * base path H2 expects in its URL, then appends the file URL prefix.
     */
    public static String fileUrl(Path file, boolean ifExists) {
        return fileUrl(file, ifExists, false, true);
    }

    /**
     * URL for probing an existing file with case-sensitive identifiers (used before it is
     * reopened in case-insensitive mode, to detect legacy names that would collide).
     */
    public static String caseSensitiveFileUrl(Path file, boolean ifExists) {
        return fileUrl(file, ifExists, false, false);
    }

    /**
     * URL for a private file-backed workspace working copy. Keeps the H2 database open
     * across short-lived connections (avoiding an open/close fsync per operation) until an
     * explicit {@code SHUTDOWN} or JVM exit; workspace lifecycle code must shut it down
     * before deleting, copying or replacing the database file.
     */
    public static String workspaceFileUrl(Path file, boolean ifExists) {
        return fileUrl(file, ifExists, true, true);
    }

    private static String fileUrl(Path file, boolean ifExists, boolean keepOpen, boolean caseInsensitive) {
        String base = basePathString(file);
        StringBuilder url = new StringBuilder("jdbc:h2:file:").append(base)
                .append(";DB_CLOSE_ON_EXIT=FALSE");
        if (caseInsensitive) {
            url.append(CASE_INSENSITIVE_IDENTIFIERS);
        }
        if (keepOpen) {
            url.append(";DB_CLOSE_DELAY=-1");
        }
        if (ifExists) {
            url.append(";IFEXISTS=TRUE");
        }
        return url.toString();
    }

    /** Strips only a trailing {@code .mv.db}; returns an absolute normalized path string. */
    public static String basePathString(Path file) {
        if (file == null) {
            throw new IllegalArgumentException("file must not be null");
        }
        String path = file.toAbsolutePath().normalize().toString();
        if (path.toLowerCase(Locale.ROOT).endsWith(MV_DB_SUFFIX)) {
            return path.substring(0, path.length() - MV_DB_SUFFIX.length());
        }
        return path;
    }

    /** URL for a uniquely named in-memory workspace that survives connection closes. */
    public static String memoryUrl(String name) {
        return "jdbc:h2:mem:" + name + ";DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE"
                + CASE_INSENSITIVE_IDENTIFIERS;
    }
}
