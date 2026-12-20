package net.weichware.jtable.app;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LoggingTest {

    @AfterEach
    void tearDown() {
        Logging.shutdown();
    }

    @Test
    void createsLogDirectoryAndWritesInfoToFile(@TempDir Path tempDir) throws Exception {
        Path logFile = tempDir.resolve("nested/config/logs/jtabular.log");
        Logging.initialize(logFile);
        LoggerFactory.getLogger(LoggingTest.class).info("hello-log-test");

        assertThat(logFile).exists();
        assertThat(Files.readString(logFile)).contains("hello-log-test");
    }

    @Test
    void failsWithClearMessageWhenLogPathIsNotWritable(@TempDir Path tempDir) throws Exception {
        Path notADirectory = tempDir.resolve("file-not-dir");
        Files.writeString(notADirectory, "x");
        Path logFile = notADirectory.resolve("logs/jtabular.log");

        assertThatThrownBy(() -> Logging.initialize(logFile))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("log");
    }
}
