package net.weichware.jtable.config;

import org.junit.jupiter.api.Test;

import java.sql.SQLException;

import static org.assertj.core.api.Assertions.assertThat;

class SettingsStoreLockDetectionTest {

    @Test
    void onlyRealLockErrorsAreRetried() {
        assertThat(SettingsStore.isLockError(
                new SQLException("Database may be already in use: \"/x/settings.db.mv.db\"", "HY000", 90020)))
                .isTrue();
        assertThat(SettingsStore.isLockError(
                new SQLException("The file is locked: /x/settings.db.mv.db", "HY000", 50000)))
                .isTrue();
        assertThat(SettingsStore.isLockError(new SQLException("outer", "HY000", 50000,
                new SQLException("The file is locked", "HY000", 50000)))).isTrue();
        // 90028 is ErrorCode.IO_EXCEPTION_1, not a lock error.
        assertThat(SettingsStore.isLockError(new SQLException("IO error writing settings", "HY000", 90028)))
                .isFalse();
        assertThat(SettingsStore.isLockError(new SQLException("Some other failure", "HY000", 42102)))
                .isFalse();
    }
}
