package net.weichware.jtable.m0;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;

/** Child process entry point for settings.db cross-process tests. */
public final class SettingsChildMain {

    private SettingsChildMain() {
    }

    public static void main(String[] args) throws Exception {
        String mode = args[0];
        String dbBase = args[1];
        String url = "jdbc:h2:file:" + dbBase + ";DB_CLOSE_ON_EXIT=FALSE";
        if ("hold".equals(mode)) {
            long millis = Long.parseLong(args[2]);
            Path readyFile = Path.of(args[3]);
            try (Connection connection = DriverManager.getConnection(url, "sa", "")) {
                Files.writeString(readyFile, "ready");
                Thread.sleep(millis);
            }
        } else if ("stress".equals(mode)) {
            int count = Integer.parseInt(args[2]);
            String prefix = args[3];
            Path readyFile = Path.of(args[4]);
            Files.writeString(readyFile, "ready");
            for (int i = 0; i < count; i++) {
                try (Connection connection = DriverManager.getConnection(url, "sa", "")) {
                    try (PreparedStatement ps = connection.prepareStatement(
                            "MERGE INTO _jtabular_setting_ (scope, owner, name, \"value\") KEY (scope, owner, name) "
                                    + "VALUES ('GLOBAL', 'test', ?, ?)")) {
                        ps.setString(1, prefix + i);
                        ps.setString(2, "v" + i);
                        ps.executeUpdate();
                    }
                }
                Thread.sleep(5);
            }
        } else {
            throw new IllegalArgumentException("unknown mode " + mode);
        }
    }
}
