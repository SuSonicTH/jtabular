package net.weichware.jtable.ui;

import net.weichware.jtable.io.CsvColumnConfig;
import net.weichware.jtable.io.CsvImportException;
import net.weichware.jtable.io.CsvTableNames;
import net.weichware.jtable.io.ImportFormat;
import net.weichware.jtable.io.TabularAnalysis;
import net.weichware.jtable.io.TabularImportConfig;
import net.weichware.jtable.io.TabularImportService;
import net.weichware.jtable.io.XlsxImportSettingsStore;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Testable per-sheet state model for multi-sheet XLSX import: selection, lazy analysis
 * state/preview/columns, header flag, editable target name, settings name and validation.
 * The wizard owns the Swing controls and commits edits into this model when switching
 * sheets or starting import.
 */
public final class XlsxImportModel {

    public static final class SheetState {
        private final int index;
        private final String sheetName;
        private boolean selected = true;
        private boolean analyzing;
        private TabularAnalysis analysis;
        private String analysisError = "";
        private boolean hasHeader = true;
        private List<CsvColumnConfig> columns = List.of();
        private String targetTableName = "";
        private boolean targetAuto = true;
        private String settingsName = "";

        SheetState(int index, String sheetName) {
            this.index = index;
            this.sheetName = sheetName == null ? "" : sheetName;
        }

        public int index() {
            return index;
        }

        public String sheetName() {
            return sheetName;
        }

        public boolean selected() {
            return selected;
        }

        public boolean analyzing() {
            return analyzing;
        }

        public TabularAnalysis analysis() {
            return analysis;
        }

        public String analysisError() {
            return analysisError;
        }

        public boolean analyzed() {
            return analysis != null && analysisError.isBlank() && !analyzing;
        }

        public boolean hasHeader() {
            return hasHeader;
        }

        public List<CsvColumnConfig> columns() {
            return columns;
        }

        public String targetTableName() {
            return targetTableName;
        }

        public boolean targetAuto() {
            return targetAuto;
        }

        public String settingsName() {
            return settingsName;
        }

        public String statusText() {
            if (analyzing) {
                return "Analyzing…";
            }
            if (!analysisError.isBlank()) {
                return "Error: " + analysisError;
            }
            if (analysis == null) {
                return "Not analyzed";
            }
            return "Ready (" + columns.size() + " column(s))";
        }
    }

    private final Path file;
    private final String workbookStem;
    private final Set<String> existingTablesLower = new HashSet<>();
    private final List<SheetState> sheets = new ArrayList<>();
    private int currentIndex;

    public XlsxImportModel(Path file, List<String> sheetNames, Collection<String> existingPublicTableNames) {
        if (file == null) {
            throw new IllegalArgumentException("Workbook file is required");
        }
        this.file = file;
        this.workbookStem = CsvTableNames.sanitizeFileName(file);
        if (existingPublicTableNames != null) {
            for (String name : existingPublicTableNames) {
                if (name != null && !name.isBlank()) {
                    existingTablesLower.add(name.trim().toLowerCase(Locale.ROOT));
                }
            }
        }
        if (sheetNames != null) {
            for (int i = 0; i < sheetNames.size(); i++) {
                sheets.add(new SheetState(i, sheetNames.get(i)));
            }
        }
        recomputeAutoTargets();
    }

    public Path file() {
        return file;
    }

    public int size() {
        return sheets.size();
    }

    public List<SheetState> sheets() {
        return List.copyOf(sheets);
    }

    public SheetState sheet(int index) {
        if (index < 0 || index >= sheets.size()) {
            throw new IndexOutOfBoundsException("No sheet at index " + index);
        }
        return sheets.get(index);
    }

    public int currentIndex() {
        return currentIndex;
    }

    public void setCurrentIndex(int index) {
        if (index < 0 || index >= sheets.size()) {
            throw new IndexOutOfBoundsException("No sheet at index " + index);
        }
        currentIndex = index;
    }

    public SheetState currentSheet() {
        return sheets.isEmpty() ? null : sheets.get(currentIndex);
    }

    public void markAnalyzing(int index) {
        SheetState state = sheet(index);
        state.analyzing = true;
        state.analysisError = "";
    }

    public void applyAnalysis(int index, TabularAnalysis analysis) {
        SheetState state = sheet(index);
        state.analysis = analysis;
        state.analyzing = false;
        state.analysisError = "";
        if (analysis != null) {
            state.hasHeader = analysis.hasHeader();
            state.columns = analysis.columns();
        }
    }

    public void markAnalysisError(int index, String message) {
        SheetState state = sheet(index);
        state.analyzing = false;
        state.analysis = null;
        state.columns = List.of();
        state.analysisError = message == null || message.isBlank() ? "Analysis failed" : message;
    }

    public void setHasHeader(int index, boolean hasHeader) {
        sheet(index).hasHeader = hasHeader;
    }

    public void updateColumns(int index, List<CsvColumnConfig> columns) {
        sheet(index).columns = columns == null ? List.of() : List.copyOf(columns);
    }

    public void setTargetTableName(int index, String targetTableName) {
        SheetState state = sheet(index);
        state.targetTableName = targetTableName == null ? "" : targetTableName.trim();
        state.targetAuto = false;
    }

    public void setTargetAuto(int index, boolean auto) {
        sheet(index).targetAuto = auto;
    }

    public void setSettingsName(int index, String settingsName) {
        sheet(index).settingsName = settingsName == null ? "" : settingsName.trim();
    }

    public void applySettings(int index, XlsxImportSettingsStore.XlsxImportSettings settings, String name) {
        if (settings == null) {
            return;
        }
        SheetState state = sheet(index);
        state.hasHeader = settings.hasHeader();
        state.columns = settings.columns();
        if (!settings.targetTableName().isBlank()) {
            state.targetTableName = settings.targetTableName().trim();
            state.targetAuto = false;
        }
        state.settingsName = name == null ? "" : name.trim();
    }

    public void setSelected(int index, boolean selected) {
        SheetState state = sheet(index);
        if (state.selected == selected) {
            return;
        }
        state.selected = selected;
        recomputeAutoTargets();
    }

    public List<SheetState> selectedSheets() {
        List<SheetState> selected = new ArrayList<>();
        for (SheetState state : sheets) {
            if (state.selected) {
                selected.add(state);
            }
        }
        return List.copyOf(selected);
    }

    /** Validates the selected sheets before import; returns null when valid. */
    public String validationError() {
        List<SheetState> selected = selectedSheets();
        if (selected.isEmpty()) {
            return "Select at least one sheet to import";
        }
        Set<String> targets = new HashSet<>();
        for (SheetState state : selected) {
            String sheetLabel = "\"" + state.sheetName + "\"";
            if (state.analyzing) {
                return "Sheet " + sheetLabel + " is still being analyzed";
            }
            if (!state.analysisError.isBlank()) {
                return "Sheet " + sheetLabel + ": " + state.analysisError;
            }
            if (state.analysis == null) {
                return "Sheet " + sheetLabel + " has not been analyzed yet";
            }
            String target = state.targetTableName.trim();
            if (target.isEmpty()) {
                return "Sheet " + sheetLabel + ": target table name is required";
            }
            try {
                CsvTableNames.validate(target);
            } catch (IllegalArgumentException e) {
                return "Sheet " + sheetLabel + ": " + e.getMessage();
            }
            String key = target.toLowerCase(Locale.ROOT);
            if (existingTablesLower.contains(key)) {
                return "Sheet " + sheetLabel + ": a table named \"" + target
                        + "\" already exists in PUBLIC";
            }
            if (!targets.add(key)) {
                return "Duplicate target table name \"" + target + "\" (sheet " + sheetLabel + ")";
            }
            try {
                TabularImportService.validateConfig(null, configFor(state));
            } catch (CsvImportException e) {
                return "Sheet " + sheetLabel + " (" + target + "): " + e.getMessage();
            }
        }
        return null;
    }

    /** Builds validated import configurations for the selected sheets in sheet order. */
    public List<TabularImportConfig> buildConfigs() {
        String error = validationError();
        if (error != null) {
            throw new IllegalStateException(error);
        }
        List<TabularImportConfig> configs = new ArrayList<>();
        for (SheetState state : sheets) {
            if (state.selected) {
                configs.add(configFor(state));
            }
        }
        return List.copyOf(configs);
    }

    private TabularImportConfig configFor(SheetState state) {
        return new TabularImportConfig(file, ImportFormat.XLSX, state.index, state.hasHeader,
                state.columns, state.targetTableName.trim());
    }

    private String suggestedTargetName(SheetState state) {
        return CsvTableNames.sanitize(workbookStem + "_" + state.sheetName);
    }

    private void recomputeAutoTargets() {
        Set<String> used = new HashSet<>(existingTablesLower);
        for (SheetState state : sheets) {
            if (state.selected && !state.targetAuto && !state.targetTableName.isBlank()) {
                used.add(state.targetTableName.trim().toLowerCase(Locale.ROOT));
            }
        }
        for (SheetState state : sheets) {
            if (!state.selected || !state.targetAuto) {
                continue;
            }
            String base = suggestedTargetName(state);
            String candidate = base;
            int suffix = 2;
            while (!used.add(candidate.toLowerCase(Locale.ROOT))) {
                candidate = withSuffix(base, suffix++);
            }
            state.targetTableName = candidate;
        }
        // Unselected auto-target sheets still keep a readable default for when they are enabled.
        for (SheetState state : sheets) {
            if (!state.selected && state.targetAuto && state.targetTableName.isBlank()) {
                state.targetTableName = suggestedTargetName(state);
            }
        }
    }

    private static String withSuffix(String base, int suffix) {
        String marker = "_" + suffix;
        int maxBase = Math.max(1, CsvTableNames.MAX_LENGTH - marker.length());
        String trimmed = base.length() > maxBase ? base.substring(0, maxBase) : base;
        return trimmed + marker;
    }
}
