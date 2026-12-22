package net.weichware.jtable.ui;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

class ProjectFileFilterTest {

    @Test
    void acceptsProjectsAndDirectoriesButNotOtherFiles(@TempDir Path dir) throws Exception {
        Path project = Files.writeString(dir.resolve("Customers.jtab.mv.db"), "x");
        Path upper = Files.writeString(dir.resolve("UPPER.JTAB.MV.DB"), "x");
        Path lock = Files.writeString(dir.resolve("Customers.jtab.lock"), "");
        Path trace = Files.writeString(dir.resolve("Customers.jtab.trace.db"), "");
        Path plainDb = Files.writeString(dir.resolve("other.mv.db"), "");
        Path text = Files.writeString(dir.resolve("notes.txt"), "");
        Path subdir = Files.createDirectory(dir.resolve("nested"));

        ProjectFileFilter filter = ProjectFileFilter.INSTANCE;
        assertThat(filter.getDescription()).isEqualTo("jtabular project (*.jtab.mv.db)");
        assertThat(filter.accept(project.toFile())).isTrue();
        assertThat(filter.accept(upper.toFile())).isTrue();
        assertThat(filter.accept(subdir.toFile())).isTrue();
        assertThat(filter.accept(lock.toFile())).isFalse();
        assertThat(filter.accept(trace.toFile())).isFalse();
        assertThat(filter.accept(plainDb.toFile())).isFalse();
        assertThat(filter.accept(text.toFile())).isFalse();
        assertThat(filter.accept(null)).isFalse();
    }
}
