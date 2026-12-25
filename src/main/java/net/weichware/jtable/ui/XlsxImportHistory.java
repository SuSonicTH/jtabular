package net.weichware.jtable.ui;

import net.weichware.jtable.config.SettingsStore;
import net.weichware.jtable.io.XlsxImportSettingsStore;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Captures the per-sheet settings that are recorded as applied XLSX import history only
 * after a multi-sheet batch succeeds.
 */
public final class XlsxImportHistory {

    public record Entry(int sheetIndex, String sheetName, String settingsName,
                        XlsxImportSettingsStore.XlsxImportSettings settings) {
    }

    private XlsxImportHistory() {
    }

    public static List<Entry> entriesFor(XlsxImportModel model) {
        if (model == null) {
            return List.of();
        }
        List<Entry> entries = new ArrayList<>();
        for (XlsxImportModel.SheetState state : model.selectedSheets()) {
            entries.add(new Entry(state.index(), state.sheetName(), state.settingsName(),
                    new XlsxImportSettingsStore.XlsxImportSettings(state.hasHeader(), state.columns(),
                            state.targetTableName().trim())));
        }
        return List.copyOf(entries);
    }

    public static void record(SettingsStore store, Path file, List<Entry> entries) {
        if (store == null || file == null || entries == null) {
            return;
        }
        for (Entry entry : entries) {
            XlsxImportSettingsStore.recordApplied(store, file, entry.sheetName(), entry.settingsName(),
                    entry.settings());
        }
    }
}
