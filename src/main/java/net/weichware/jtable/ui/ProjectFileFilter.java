package net.weichware.jtable.ui;

import net.weichware.jtable.storage.ProjectFiles;

import javax.swing.filechooser.FileFilter;
import java.io.File;
import java.util.Locale;

/**
 * File filter for jtabular project files ({@code *.jtab.mv.db}).
 *
 * <p>{@link javax.swing.filechooser.FileNameExtensionFilter} compares only the text after the
 * last dot, so it cannot match the compound {@code .jtab.mv.db} suffix. This filter matches the
 * full suffix so project files remain visible in Open/Save dialogs.
 */
public final class ProjectFileFilter extends FileFilter {

    public static final ProjectFileFilter INSTANCE = new ProjectFileFilter();

    private ProjectFileFilter() {
    }

    @Override
    public boolean accept(File f) {
        if (f == null) {
            return false;
        }
        if (f.isDirectory()) {
            return true;
        }
        return f.getName().toLowerCase(Locale.ROOT).endsWith(ProjectFiles.PHYSICAL_SUFFIX);
    }

    @Override
    public String getDescription() {
        return "jtabular project (*" + ProjectFiles.PHYSICAL_SUFFIX + ")";
    }
}
