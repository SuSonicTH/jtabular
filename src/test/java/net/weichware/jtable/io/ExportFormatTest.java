package net.weichware.jtable.io;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

class ExportFormatTest {

    @Test
    void fixedWidthPreservesExistingExtension() {
        assertThat(ExportFormat.FIXED_WIDTH.ensureExtension(Path.of("/home/mike/Test.EDR")))
                .isEqualTo(Path.of("/home/mike/Test.EDR"));
    }

    @Test
    void extensionIsAddedWhenFileNameHasNone() {
        assertThat(ExportFormat.FIXED_WIDTH.ensureExtension(Path.of("/home/mike/Test")))
                .isEqualTo(Path.of("/home/mike/Test.dat"));
        assertThat(ExportFormat.CSV.ensureExtension(Path.of("report")))
                .isEqualTo(Path.of("report.csv"));
    }

    @Test
    void dotsInDirectoriesOrLeadingDotsDoNotCountAsExtensions() {
        assertThat(ExportFormat.FIXED_WIDTH.ensureExtension(Path.of("/home/mike.dir/Test")))
                .isEqualTo(Path.of("/home/mike.dir/Test.dat"));
        assertThat(ExportFormat.FIXED_WIDTH.ensureExtension(Path.of(".hidden")))
                .isEqualTo(Path.of(".hidden.dat"));
    }

    @Test
    void matchingExtensionIsNotDuplicated() {
        assertThat(ExportFormat.FIXED_WIDTH.ensureExtension(Path.of("report.DAT")))
                .isEqualTo(Path.of("report.DAT"));
    }
}
