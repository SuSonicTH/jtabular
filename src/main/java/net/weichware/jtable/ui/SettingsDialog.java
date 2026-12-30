package net.weichware.jtable.ui;

import net.weichware.jtable.app.AppContext;
import net.weichware.jtable.app.MainWindow;
import net.weichware.jtable.config.ColumnDisplay;
import net.weichware.jtable.config.DisplayDefaults;
import net.weichware.jtable.config.DisplaySettingsValidator;
import net.weichware.jtable.model.StyleRule;
import net.weichware.jtable.model.StyleRuleValidator;

import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTabbedPane;
import javax.swing.JTextField;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.FlowLayout;
import java.awt.Window;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Settings dialog with two explicit file-scoped tabs: "Global defaults (new files)" stored
 * in settings.json and "This file" stored in the project's FILE snapshot. Connections and
 * Drivers live in their own immediate-effect manager dialogs. Copying global defaults is
 * staged in "This file" until Save; the theme control applies and persists immediately.
 */
public final class SettingsDialog {

    private SettingsDialog() {
    }

    private static final class ScopePanel extends JPanel {
        final Map<String, JTextField> fields = new LinkedHashMap<>();
        final JComboBox<String> alignmentCombo = new JComboBox<>(new String[]{"Default", "Left", "Center", "Right"});
        private final FormLayout form = new FormLayout();
        private final JLabel rulesLabel = new JLabel();
        private List<StyleRule> rules = new ArrayList<>();

        ScopePanel(Map<String, String> values, List<StyleRule> initialRules) {
            super(new BorderLayout());
            form.setBorder(UiSizing.emptyBorder(10, 10, 10, 10));
            addField("Null display", DisplayDefaults.KEY_NULL_DISPLAY,
                    "Text shown for NULL values (blank = empty)");
            addField("Date format", DisplayDefaults.KEY_DATE_FORMAT,
                    "DateTimeFormatter pattern, e.g. uuuu-MM-dd");
            addField("Time format", DisplayDefaults.KEY_TIME_FORMAT,
                    "DateTimeFormatter pattern, e.g. HH:mm:ss");
            addField("Timestamp format", DisplayDefaults.KEY_TIMESTAMP_FORMAT,
                    "DateTimeFormatter pattern, e.g. uuuu-MM-dd HH:mm:ss");
            addField("Timestamp with time zone format", DisplayDefaults.KEY_TIMESTAMP_TZ_FORMAT,
                    "DateTimeFormatter pattern, e.g. uuuu-MM-dd HH:mm:ssXXX");
            addField("Decimal/number format", DisplayDefaults.KEY_DECIMAL_FORMAT,
                    "DecimalFormat pattern, e.g. #,##0.###");
            addField("Boolean true text", DisplayDefaults.KEY_BOOLEAN_TRUE,
                    "Display text for TRUE");
            addField("Boolean false text", DisplayDefaults.KEY_BOOLEAN_FALSE,
                    "Display text for FALSE");
            addField("Default column width (px)", DisplayDefaults.KEY_DEFAULT_WIDTH,
                    "Default width for columns without an override (20–5000)");
            alignmentCombo.setToolTipText("Default alignment for columns without an override; Default uses type rules");
            form.addRow("Default alignment", alignmentCombo,
                    "Default uses numbers right, booleans center, text left");
            JPanel rulesRow = new JPanel(new FlowLayout(FlowLayout.LEFT, UiSizing.px(6), UiSizing.px(2)));
            JButton editRules = new JButton("Default style rules…");
            editRules.addActionListener(e -> StyleRuleEditorDialog.showDefaultRules(this,
                    "Default Conditional Style Rules", rules, StyleRuleValidator::validateUnbound,
                    StyleRuleValidator.SCOPE_DEFAULT, StyleRuleValidator.DEFAULT_OWNER_ID)
                    .ifPresent(this::setRules));
            rulesRow.add(editRules);
            rulesRow.add(rulesLabel);
            form.addFullRow(rulesRow);
            JScrollPane scroll = new JScrollPane(form);
            scroll.setBorder(null);
            add(scroll, BorderLayout.CENTER);
            applyValues(values);
            setRules(initialRules);
        }

        void setRules(List<StyleRule> rules) {
            this.rules = rules == null ? new ArrayList<>() : new ArrayList<>(rules);
            rulesLabel.setText(rules.isEmpty() ? "(none — no default conditional styles)"
                    : rules.size() + " default rule(s)");
        }

        List<StyleRule> rules() {
            return new ArrayList<>(rules);
        }

        private void addField(String label, String key, String tooltip) {
            JTextField field = new JTextField(26);
            field.setToolTipText(tooltip);
            fields.put(key, field);
            form.addRow(key, label, field, null);
        }

        void applyValues(Map<String, String> values) {
            Map<String, String> complete = DisplayDefaults.completeSnapshot(values);
            for (Map.Entry<String, JTextField> entry : fields.entrySet()) {
                entry.getValue().setText(complete.getOrDefault(entry.getKey(), ""));
            }
            ColumnDisplay.Alignment alignment = ColumnDisplay.Alignment.parse(
                    complete.get(DisplayDefaults.KEY_DEFAULT_ALIGNMENT));
            alignmentCombo.setSelectedItem(alignment.displayName());
        }

        Map<String, String> values() {
            Map<String, String> values = new LinkedHashMap<>();
            for (Map.Entry<String, JTextField> entry : fields.entrySet()) {
                values.put(entry.getKey(), entry.getValue().getText());
            }
            Object selected = alignmentCombo.getSelectedItem();
            ColumnDisplay.Alignment alignment = ColumnDisplay.Alignment.parse(
                    selected == null ? null : selected.toString());
            values.put(DisplayDefaults.KEY_DEFAULT_ALIGNMENT, alignment.name());
            return values;
        }

        /** Applies field-level errors from display validation; returns true when valid. */
        boolean validateAndShow() {
            form.clearErrors();
            List<String> errors = DisplaySettingsValidator.validate(values());
            List<String> ruleErrors = StyleRuleValidator.validateUnbound(rules);
            boolean valid = errors.isEmpty() && ruleErrors.isEmpty();
            for (String error : errors) {
                String fieldId = fieldIdForError(error);
                if (fieldId != null) {
                    form.setFieldError(fieldId, error);
                } else {
                    form.setGeneralError(error);
                }
            }
            if (!ruleErrors.isEmpty()) {
                form.setGeneralError(String.join("\n", ruleErrors));
            }
            return valid;
        }

        void focusFirstError() {
            form.focusFirstInvalid();
        }

        void refreshThemeColors() {
            form.refreshThemeColors();
        }

        private static String fieldIdForError(String error) {
            if (error == null) {
                return null;
            }
            if (error.startsWith("Default column width")) {
                return DisplayDefaults.KEY_DEFAULT_WIDTH;
            }
            if (error.startsWith("Date format")) {
                return DisplayDefaults.KEY_DATE_FORMAT;
            }
            if (error.startsWith("Time format")) {
                return DisplayDefaults.KEY_TIME_FORMAT;
            }
            if (error.startsWith("Timestamp with time zone format")) {
                return DisplayDefaults.KEY_TIMESTAMP_TZ_FORMAT;
            }
            if (error.startsWith("Timestamp format")) {
                return DisplayDefaults.KEY_TIMESTAMP_FORMAT;
            }
            if (error.startsWith("Decimal format")) {
                return DisplayDefaults.KEY_DECIMAL_FORMAT;
            }
            return null;
        }
    }

    public static void show(Component parent, AppContext context, MainWindow mainWindow) {
        Window owner = parent == null ? null : javax.swing.SwingUtilities.getWindowAncestor(parent);
        JDialog dialog = Dialogs.modal(owner, "Settings");

        ScopePanel globalPanel = new ScopePanel(DisplayDefaults.completeSnapshot(
                context.globalSettings().defaults()), context.globalDefaultRules());
        ScopePanel filePanel = new ScopePanel(DisplayDefaults.completeSnapshot(
                context.workspace().rememberedSnapshot()), context.workspace().rememberedDefaultRules());

        JTabbedPane tabs = new JTabbedPane();
        tabs.addTab("Global defaults (new files)", globalPanel);
        tabs.addTab("This file", filePanel);
        tabs.setMnemonicAt(0, java.awt.event.KeyEvent.VK_G);
        tabs.setMnemonicAt(1, java.awt.event.KeyEvent.VK_T);

        JLabel pendingLabel = new JLabel(" ");
        pendingLabel.setForeground(ThemeColors.warningForeground());
        pendingLabel.setVisible(false);

        JComboBox<String> themeCombo = new JComboBox<>(new String[]{"Light", "Dark"});
        boolean dark = "dark".equalsIgnoreCase(context.uiState("ui.theme", "light"));
        themeCombo.setSelectedItem(dark ? "Dark" : "Light");
        themeCombo.setToolTipText("Theme applies and persists immediately; Cancel does not revert it");
        themeCombo.addActionListener(e -> {
            boolean selectedDark = "Dark".equals(themeCombo.getSelectedItem());
            if (mainWindow != null) {
                if (selectedDark != mainWindow.isDarkTheme()) {
                    mainWindow.applyDarkThemeFromSettings(selectedDark);
                }
            } else {
                context.saveUiState("ui.theme", selectedDark ? "dark" : "light");
            }
        });
        JPanel themeRow = new JPanel(new FlowLayout(FlowLayout.LEFT, UiSizing.px(6), UiSizing.px(2)));
        JLabel themeLabel = new JLabel("Theme (applies immediately):");
        themeLabel.setLabelFor(themeCombo);
        themeRow.add(themeLabel);
        themeRow.add(themeCombo);
        themeRow.add(new JLabel("<html><i>Applied and persisted immediately; Cancel does not revert it.</i></html>"));

        JButton connections = new JButton("Manage Connections…");
        connections.addActionListener(e -> ConnectionsManagerDialog.show(dialog, context));
        JButton drivers = new JButton("Manage Drivers…");
        drivers.addActionListener(e -> DriversManagerDialog.show(dialog, context));
        JPanel managerLinks = new JPanel(new FlowLayout(FlowLayout.LEFT, UiSizing.px(4), UiSizing.px(2)));
        managerLinks.add(new JLabel("Immediate-effect managers:"));
        managerLinks.add(connections);
        managerLinks.add(drivers);

        JButton copyGlobal = new JButton("Copy global defaults into this file");
        copyGlobal.setToolTipText("Stage the values shown on the Global defaults tab in This file; "
                + "they are applied only when you click Save");
        Runnable copyAction = () -> {
            Map<String, String> globalValues = globalPanel.values();
            List<StyleRule> globalRules = globalPanel.rules();
            List<String> errors = new ArrayList<>(DisplaySettingsValidator.validate(globalValues));
            errors.addAll(StyleRuleValidator.validateUnbound(globalRules));
            if (!errors.isEmpty()) {
                Dialogs.showValidation(dialog, "Invalid global defaults", errors);
                return;
            }
            filePanel.applyValues(globalValues);
            filePanel.setRules(globalRules);
            boolean valuesSame = DisplayDefaults.completeSnapshot(globalValues).equals(
                    DisplayDefaults.completeSnapshot(context.workspace().rememberedSnapshot()));
            boolean rulesSame = StyleRuleValidator.sameRules(globalRules,
                    context.workspace().rememberedDefaultRules());
            if (valuesSame && rulesSame) {
                pendingLabel.setText("Global defaults already match this file.");
                pendingLabel.setForeground(ThemeColors.mutedForeground());
            } else {
                pendingLabel.setText("Pending: Global defaults are staged in This file — click Save to apply or Cancel to discard.");
                pendingLabel.setForeground(ThemeColors.warningForeground());
            }
            pendingLabel.setVisible(true);
            tabs.setSelectedIndex(1);
        };
        copyGlobal.addActionListener(e -> copyAction.run());

        JButton save = new JButton("Save");
        JButton cancel = new JButton("Cancel");
        cancel.addActionListener(e -> dialog.dispose());
        save.addActionListener(e -> {
            boolean globalValid = globalPanel.validateAndShow();
            boolean fileValid = filePanel.validateAndShow();
            if (!globalValid || !fileValid) {
                if (!globalValid) {
                    tabs.setSelectedIndex(0);
                    globalPanel.focusFirstError();
                } else {
                    tabs.setSelectedIndex(1);
                    filePanel.focusFirstError();
                }
                return;
            }
            Map<String, String> globalValues = globalPanel.values();
            Map<String, String> fileValues = filePanel.values();
            List<StyleRule> globalRules = globalPanel.rules();
            List<StyleRule> fileRules = filePanel.rules();
            boolean globalValuesChanged = !DisplayDefaults.completeSnapshot(globalValues)
                    .equals(DisplayDefaults.completeSnapshot(context.globalSettings().defaults()));
            boolean globalRulesChanged = !StyleRuleValidator.sameRules(globalRules, context.globalDefaultRules());
            boolean fileValuesChanged = !DisplayDefaults.completeSnapshot(fileValues)
                    .equals(DisplayDefaults.completeSnapshot(context.workspace().rememberedSnapshot()));
            boolean fileRulesChanged = !StyleRuleValidator.sameRules(fileRules,
                    context.workspace().rememberedDefaultRules());
            boolean fileChanged = fileValuesChanged || fileRulesChanged;
            try {
                if (globalValuesChanged) {
                    context.saveGlobalDefaults(globalValues);
                }
                if (globalRulesChanged) {
                    context.saveGlobalDefaultRules(globalRules);
                }
                if (fileChanged) {
                    context.applyFileSnapshot(fileValues, fileRules);
                }
            } catch (RuntimeException ex) {
                Dialogs.showError(dialog, "Could not save settings", ex.getMessage());
                return;
            }
            if (fileChanged && mainWindow != null) {
                mainWindow.reloadDisplaySettingsAfterSnapshotChange();
            }
            context.status("Settings saved" + (fileChanged ? " (this file snapshot updated)" : ""));
            dialog.dispose();
        });

        JPanel leftButtons = new JPanel(new FlowLayout(FlowLayout.LEFT, UiSizing.px(6), UiSizing.px(4)));
        leftButtons.add(copyGlobal);
        JPanel rightButtons = DialogButtons.panel(
                DialogButtons.primary(save), DialogButtons.cancel(cancel));
        JPanel buttons = new JPanel(new BorderLayout());
        buttons.add(leftButtons, BorderLayout.WEST);
        buttons.add(rightButtons, BorderLayout.EAST);
        DialogButtons.setDefaultButton(dialog.getRootPane(), save);

        JPanel top = new JPanel(new BorderLayout());
        top.add(themeRow, BorderLayout.NORTH);
        top.add(managerLinks, BorderLayout.SOUTH);
        JPanel north = new JPanel(new BorderLayout());
        north.add(top, BorderLayout.NORTH);
        north.add(pendingLabel, BorderLayout.SOUTH);
        pendingLabel.setBorder(UiSizing.emptyBorder(2, 10, 2, 10));

        Runnable refreshThemeColors = () -> {
            globalPanel.refreshThemeColors();
            filePanel.refreshThemeColors();
            pendingLabel.setForeground(ThemeColors.warningForeground());
        };
        themeCombo.addActionListener(e -> refreshThemeColors.run());
        Runnable themeCleanup = ThemeColors.onAppearanceChange(refreshThemeColors);
        dialog.addWindowListener(new java.awt.event.WindowAdapter() {
            @Override
            public void windowClosed(java.awt.event.WindowEvent e) {
                themeCleanup.run();
            }
        });
        JPanel content = new JPanel(new BorderLayout());
        content.add(north, BorderLayout.NORTH);
        content.add(tabs, BorderLayout.CENTER);
        content.add(buttons, BorderLayout.SOUTH);
        dialog.setContentPane(content);
        UiSizing.fitWindow(dialog, UiSizing.logicalDimension(460, 340),
                UiSizing.logicalDimension(620, 520));
        Dialogs.installKeyboard(dialog.getRootPane(), save, dialog::dispose);
        Dialogs.firstFocus(dialog, themeCombo);
        dialog.setLocationRelativeTo(parent);
        if (!java.awt.GraphicsEnvironment.isHeadless()) {
            dialog.setVisible(true);
        }
    }
}
