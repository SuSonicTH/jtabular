package net.weichware.jtable.app;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.encoder.PatternLayoutEncoder;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.ConsoleAppender;
import ch.qos.logback.core.rolling.RollingFileAppender;
import ch.qos.logback.core.rolling.SizeAndTimeBasedRollingPolicy;
import ch.qos.logback.core.util.FileSize;
import net.weichware.jtable.config.ConfigLocator;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/**
 * Configures SLF4J/Logback: rolling file log under the resolved config directory and a
 * WARN-only console appender. Fails with a clear error when the log directory/file is
 * not writable.
 */
public final class Logging {

    private static final String FILE_PATTERN =
            "%d{yyyy-MM-dd HH:mm:ss.SSS} %-5level [%thread] %logger{36} - %msg%n";
    private static final String CONSOLE_PATTERN = "%-5level %logger{36} - %msg%n";

    private Logging() {
    }

    public static void initialize(ConfigLocator config) throws IOException {
        initialize(config.logFile());
    }

    public static void initialize(Path logFile) throws IOException {
        Path logsDir = logFile.toAbsolutePath().normalize().getParent();
        if (logsDir == null) {
            throw new IOException("Invalid log file path: " + logFile);
        }
        try {
            Files.createDirectories(logsDir);
        } catch (IOException e) {
            throw new IOException("Cannot create log directory " + logsDir + ": " + e.getMessage(), e);
        }
        if (!Files.isDirectory(logsDir) || !Files.isWritable(logsDir)) {
            throw new IOException("Log directory is not writable: " + logsDir);
        }
        try {
            Files.writeString(logFile, "", StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) {
            throw new IOException("Cannot write log file " + logFile + ": " + e.getMessage(), e);
        }

        LoggerContext context = (LoggerContext) LoggerFactory.getILoggerFactory();
        context.reset();

        PatternLayoutEncoder fileEncoder = new PatternLayoutEncoder();
        fileEncoder.setContext(context);
        fileEncoder.setPattern(FILE_PATTERN);
        fileEncoder.start();

        RollingFileAppender<ILoggingEvent> fileAppender = new RollingFileAppender<>();
        fileAppender.setContext(context);
        fileAppender.setName("FILE");
        fileAppender.setFile(logFile.toString());
        SizeAndTimeBasedRollingPolicy<ILoggingEvent> policy = new SizeAndTimeBasedRollingPolicy<>();
        policy.setContext(context);
        policy.setParent(fileAppender);
        policy.setFileNamePattern(logFile + ".%d{yyyy-MM-dd}.%i.gz");
        policy.setMaxFileSize(FileSize.valueOf("10MB"));
        policy.setMaxHistory(14);
        policy.setTotalSizeCap(FileSize.valueOf("200MB"));
        policy.start();
        fileAppender.setRollingPolicy(policy);
        fileAppender.setEncoder(fileEncoder);
        fileAppender.start();

        PatternLayoutEncoder consoleEncoder = new PatternLayoutEncoder();
        consoleEncoder.setContext(context);
        consoleEncoder.setPattern(CONSOLE_PATTERN);
        consoleEncoder.start();

        ConsoleAppender<ILoggingEvent> consoleAppender = new ConsoleAppender<>();
        consoleAppender.setContext(context);
        consoleAppender.setName("CONSOLE");
        consoleAppender.setEncoder(consoleEncoder);
        ch.qos.logback.classic.filter.ThresholdFilter warnFilter =
                new ch.qos.logback.classic.filter.ThresholdFilter();
        warnFilter.setLevel("WARN");
        warnFilter.start();
        consoleAppender.addFilter(warnFilter);
        consoleAppender.start();

        Logger root = context.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
        root.setLevel(Level.INFO);
        root.addAppender(fileAppender);
        root.addAppender(consoleAppender);
    }

    /** Stops the logging context (used by tests/orderly shutdown). */
    public static void shutdown() {
        if (LoggerFactory.getILoggerFactory() instanceof LoggerContext context) {
            context.stop();
        }
    }
}
