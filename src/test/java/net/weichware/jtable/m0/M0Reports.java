package net.weichware.jtable.m0;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/** Writes M0 probe reports under {@code target/m0-reports}. */
public final class M0Reports {

    private static final Path DIR = Path.of("target", "m0-reports");

    private M0Reports() {
    }

    public static Path write(String name, String content) {
        try {
            Files.createDirectories(DIR);
            Path file = DIR.resolve(name);
            Files.writeString(file, content, StandardCharsets.UTF_8);
            return file;
        } catch (IOException e) {
            throw new RuntimeException("Cannot write M0 report " + name, e);
        }
    }

    public static String sqlString(String raw) {
        return "'" + raw.replace("'", "''") + "'";
    }
}
