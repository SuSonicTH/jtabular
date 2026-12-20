package net.weichware.jtable.ui;

import net.weichware.jtable.app.AppContext;
import net.weichware.jtable.app.MainWindow;
import net.weichware.jtable.config.ColumnDisplay;
import net.weichware.jtable.config.DisplayDefaults;
import net.weichware.jtable.config.DisplaySettingsValidator;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JTabbedPane;
import javax.swing.JTextField;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.FlowLayout;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.Window;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Settings dialog with two explicit scopes: "Global defaults (new files)" stored in
 * settings.db and "This file" stored in the project's FILE snapshot, plus the explicit
 * "Copy global defaults into this file" action and light/dark theme selection. Format
 * patterns are validated with sample round-trips before anything is written.
 */
public final class SettingsDialog {

    private SettingsDialog() {
    }

    private static final class ScopePanel extends JPanel {
        final Map<String, JTextField> fields = new LinkedHashMap<>();
        final JComboBox<String> alignmentCombo = new JComboBox<>(new String[]{"Default", "Left", "Center", "Right"});

        ScopePanel(Map<String, String> values) {
            super(new GridBagLayout());
            setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));
            GridBagConstraints c = new GridBagConstraints();
            c.insets = new Insets(3, 4, 3, 4);
            c.anchor = GridBagConstraints.WEST;
            c.fill = GridBagConstraints.HORIZONTAL;
            int row = 0;
            row = addField(c, row, "Null display", DisplayDefaults.KEY_NULL_DISPLAY,
                    "Text shown for NULL values (blank = empty)");
            row = addField(c, row, "Date format", DisplayDefaults.KEY_DATE_FORMAT,
                    "DateTimeFormatter pattern, e.g. uuuu-MM-dd");
            row = addField(c, row, "Time format", DisplayDefaults.KEY_TIME_FORMAT,
                    "DateTimeFormatter pattern, e.g. HH:mm:ss");
            row = addField(c, row, "Timestamp format", DisplayDefaults.KEY_TIMESTAMP_FORMAT,
                    "DateTimeFormatter pattern, e.g. uuuu-MM-dd HH:mm:ss");
            row = addField(c, row, "Timestamp with time zone format", DisplayDefaults.KEY_TIMESTAMP_TZ_FORMAT,
                    "DateTimeFormatter pattern, e.g. uuuu-MM-dd HH:mm:ssXXX");
            row = addField(c, row, "Decimal/number format", DisplayDefaults.KEY_DECIMAL_FORMAT,
                    "DecimalFormat pattern, e.g. #,##0.###");
            row = addField(c, row, "Boolean true text", DisplayDefaults.KEY_BOOLEAN_TRUE,
                    "Display text for TRUE");
            row = addField(c, row, "Boolean false text", DisplayDefaults.KEY_BOOLEAN_FALSE,
                    "Display text for FALSE");
            row = addField(c, row, "Default column width (px)", DisplayDefaults.KEY_DEFAULT_WIDTH,
                    "Default width for columns without an override (20–5000)");
            addLabel(c, row, "Default alignment");
            alignmentCombo.setToolTipText("Default alignment for columns without an override; Default uses type rules");
            c.gridx = 1;
            c.gridy = row;
            c.weightx = 1;
            add(alignmentCombo, c);
            c.gridx = 2;
            c.weightx = 0;
            add(new JLabel("<html><i>Default uses numbers right, booleans center, text left</i></html>"), c);
            applyValues(values);
        }

        private int addField(GridBagConstraints c, int row, String label, String key, String tooltip) {
            addLabel(c, row, label);
            JTextField field = new JTextField(26);
            field.setToolTipText(tooltip);
            fields.put(key, field);
            c.gridx = 1;
            c.gridy = row;
            c.weightx = 1;
            add(field, c);
            c.gridx = 2;
            c.weightx = 0;
            return row + 1;
        }

        private void addLabel(GridBagConstraints c, int row, String text) {
            c.gridx = 0;
            c.gridy = row;
            c.weightx = 0;
            add(new JLabel(text), c);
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
    }

    public static void show(Component parent, AppContext context, MainWindow mainWindow) {
        Window owner = parent == null ? null : javax.swing.SwingUtilities.getWindowAncestor(parent);
        JDialog dialog = new JDialog(owner, "Settings", JDialog.ModalityType.APPLICATION_MODAL);
        dialog.setDefaultCloseOperation(JDialog.DISPOSE_ON_CLOSE);

        ScopePanel globalPanel = new ScopePanel(DisplayDefaults.completeSnapshot(
                context.globalSettings().defaults()));
        ScopePanel filePanel = new ScopePanel(DisplayDefaults.completeSnapshot(
                context.workspace().rememberedSnapshot()));

        JTabbedPane tabs = new JTabbedPane();
        tabs.addTab("Global defaults (new files)", globalPanel);
        tabs.addTab("This file", filePanel);

        JComboBox<String> themeCombo = new JComboBox<>(new String[]{"Light", "Dark"});
        boolean dark = "dark".equalsIgnoreCase(context.uiState("ui.theme", "light"));
        themeCombo.setSelectedItem(dark ? "Dark" : "Light");
        JPanel themeRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 2));
        themeRow.add(new JLabel("Theme:"));
        themeRow.add(themeCombo);
        themeRow.add(new JLabel("(stored in settings.db UI state)"));

        JButton copyGlobal = new JButton("Copy global defaults into this file");
        copyGlobal.setToolTipText("Replace this file's display snapshot with the values shown on the "
                + "Global defaults tab and mark the project dirty");
        copyGlobal.addActionListener(e -> {
            Map<String, String> globalValues = globalPanel.values();
            List<String> errors = new ArrayList<>(DisplaySettingsValidator.validate(globalValues));
            if (!errors.isEmpty()) {
                JOptionPane.showMessageDialog(dialog, String.join("\n", errors),
                        "Invalid global defaults", JOptionPane.WARNING_MESSAGE);
                return;
            }
            if (DisplayDefaults.completeSnapshot(globalValues).equals(DisplayDefaults.completeSnapshot(
                    context.workspace().rememberedSnapshot()))) {
                filePanel.applyValues(globalValues);
                context.status("Global defaults already match this file; no changes made");
                return;
            }
            try {
                context.applyFileSnapshot(globalValues);
                filePanel.applyValues(globalValues);
                if (mainWindow != null) {
                    mainWindow.reloadDisplaySettingsAfterSnapshotChange();
                }
                context.status("Copied global defaults into this file");
            } catch (RuntimeException ex) {
                JOptionPane.showMessageDialog(dialog, ex.getMessage(),
                        "Could not copy global defaults", JOptionPane.WARNING_MESSAGE);
            }
        });

        JButton save = new JButton("Save");
        JButton cancel = new JButton("Cancel");
        cancel.addActionListener(e -> dialog.dispose());
        save.addActionListener(e -> {
            Map<String, String> globalValues = globalPanel.values();
            Map<String, String> fileValues = filePanel.values();
            List<String> errors = new ArrayList<>();
            for (String error : DisplaySettingsValidator.validate(globalValues)) {
                errors.add("Global defaults: " + error);
            }
            for (String error : DisplaySettingsValidator.validate(fileValues)) {
                errors.add("This file: " + error);
            }
            if (!errors.isEmpty()) {
                JOptionPane.showMessageDialog(dialog, String.join("\n", errors),
                        "Invalid settings", JOptionPane.WARNING_MESSAGE);
                return;
            }
            boolean globalChanged = !DisplayDefaults.completeSnapshot(globalValues)
                    .equals(DisplayDefaults.completeSnapshot(context.globalSettings().defaults()));
            boolean fileChanged = !DisplayDefaults.completeSnapshot(fileValues)
                    .equals(DisplayDefaults.completeSnapshot(context.workspace().rememberedSnapshot()));
            try {
                if (globalChanged) {
                    context.saveGlobalDefaults(globalValues);
                }
                if (fileChanged) {
                    context.applyFileSnapshot(fileValues);
                }
            } catch (RuntimeException ex) {
                JOptionPane.showMessageDialog(dialog, ex.getMessage(),
                        "Could not save settings", JOptionPane.WARNING_MESSAGE);
                return;
            }
            boolean selectedDark = "Dark".equals(themeCombo.getSelectedItem());
            if (mainWindow != null && selectedDark != mainWindow.isDarkTheme()) {
                mainWindow.applyDarkThemeFromSettings(selectedDark);
            } else {
                context.saveUiState("ui.theme", selectedDark ? "dark" : "light");
            }
            if (fileChanged && mainWindow != null) {
                mainWindow.reloadDisplaySettingsAfterSnapshotChange();
            }
            context.status("Settings saved" + (fileChanged ? " (this file snapshot updated)" : ""));
            dialog.dispose();
        });

        JPanel buttons = new JPanel(new BorderLayout());
        JPanel leftButtons = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 4));
        leftButtons.add(copyGlobal);
        JPanel rightButtons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 4));
        rightButtons.add(save);
        rightButtons.add(cancel);
        buttons.add(leftButtons, BorderLayout.WEST);
        buttons.add(rightButtons, BorderLayout.EAST);

        JPanel top = new JPanel(new BorderLayout());
        top.add(themeRow, BorderLayout.WEST);

        JPanel content = new JPanel(new BorderLayout());
        content.add(top, BorderLayout.NORTH);
        content.add(tabs, BorderLayout.CENTER);
        content.add(buttons, BorderLayout.SOUTH);
        dialog.setContentPane(content);
        dialog.pack();
        dialog.setLocationRelativeTo(parent);
        dialog.setVisible(true);
    }
}
