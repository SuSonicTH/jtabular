package net.weichware.jtable.storage;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Locale;

/** Project file naming helpers for {@code <name>.jtab.mv.db}. */
public final class ProjectFiles {

    public static final String PROJECT_SUFFIX = ".jtab";
    public static final String PHYSICAL_SUFFIX = ".jtab.mv.db";
    public static final String MV_DB_SUFFIX = ".mv.db";

    private ProjectFiles() {
    }

    /** Normalizes an Open/Save target to the physical {@code <name>.jtab.mv.db} path. */
    public static Path physicalPath(Path input) {
        if (input == null) {
            throw new IllegalArgumentException("Project path must not be null");
        }
        Path absolute = input.toAbsolutePath().normalize();
        Path parent = absolute.getParent();
        String name = absolute.getFileName().toString();
        String lower = name.toLowerCase(Locale.ROOT);
        if (lower.endsWith(PHYSICAL_SUFFIX)) {
            // Already a project file path; keep its actual suffix casing (e.g. UPPER.JTAB.MV.DB).
            return absolute;
        }
        if (lower.endsWith(MV_DB_SUFFIX)) {
            name = name.substring(0, name.length() - MV_DB_SUFFIX.length());
        }
        if (name.toLowerCase(Locale.ROOT).endsWith(PROJECT_SUFFIX)) {
            name = name.substring(0, name.length() - PROJECT_SUFFIX.length());
        }
        if (name.isBlank()) {
            throw new IllegalArgumentException("Project name must not be blank: " + input);
        }
        String physical = name + PHYSICAL_SUFFIX;
        return parent == null ? Path.of(physical) : parent.resolve(physical);
    }

    /** Display name without {@code .jtab.mv.db}, {@code .mv.db} or {@code .jtab} suffixes. */
    public static String displayName(Path file) {
        if (file == null) {
            return "Untitled";
        }
        Path fileName = file.getFileName();
        if (fileName == null) {
            return file.toString();
        }
        String name = fileName.toString();
        if (name.toLowerCase(Locale.ROOT).endsWith(MV_DB_SUFFIX)) {
            name = name.substring(0, name.length() - MV_DB_SUFFIX.length());
        }
        if (name.toLowerCase(Locale.ROOT).endsWith(PROJECT_SUFFIX)) {
            name = name.substring(0, name.length() - PROJECT_SUFFIX.length());
        }
        return name.isBlank() ? file.toString() : name;
    }

    /** Derives the sidecar lock path {@code <name>.jtab.lock} from a physical project path. */
    public static Path lockFile(Path physicalFile) {
        return Path.of(H2Urls.basePathString(physicalFile) + ".lock");
    }

    /** Deletes a directory tree without following links. */
    public static void deleteRecursively(Path dir) throws IOException {
        if (dir == null || !Files.exists(dir)) {
            return;
        }
        Files.walkFileTree(dir, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                Files.deleteIfExists(file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path directory, IOException exc) throws IOException {
                if (exc != null) {
                    throw exc;
                }
                Files.deleteIfExists(directory);
                return FileVisitResult.CONTINUE;
            }
        });
    }
}
