package net.weichware.jtable.m0;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;

/** Runs inside a child JVM whose classpath is the shaded jar (path may contain spaces). */
public final class ShadedJarProbeMain {

    private ShadedJarProbeMain() {
    }

    public static void main(String[] args) throws Exception {
        System.out.println("driver.h2=" + DriverManager.getDriver("jdbc:h2:mem:probe").getClass().getName());
        System.out.println("driver.pg=" + DriverManager.getDriver("jdbc:postgresql://localhost/db").getClass().getName());
        System.out.println("driver.sqlite=" + DriverManager.getDriver("jdbc:sqlite::memory:").getClass().getName());
        System.out.println("driver.mariadb=" + DriverManager.getDriver("jdbc:mariadb://localhost/db").getClass().getName());

        try (Connection c = DriverManager.getConnection(
                "jdbc:h2:mem:shaded;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE", "sa", "");
             Statement st = c.createStatement()) {
            st.execute("CREATE TABLE t(x INT)");
            st.execute("INSERT INTO t VALUES (41)");
            try (ResultSet rs = st.executeQuery("SELECT x + 1 FROM t")) {
                rs.next();
                System.out.println("h2.result=" + rs.getInt(1));
            }
            System.out.println("h2.product=" + c.getMetaData().getDatabaseProductName() + " "
                    + c.getMetaData().getDatabaseProductVersion());
        }
        try (Connection c = DriverManager.getConnection("jdbc:sqlite::memory:");
             Statement st = c.createStatement();
             ResultSet rs = st.executeQuery("SELECT sqlite_version()")) {
            rs.next();
            System.out.println("sqlite.version=" + rs.getString(1));
        }
    }
}
