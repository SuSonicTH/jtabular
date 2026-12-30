package net.weichware.jtable.ui;

import net.weichware.jtable.io.CsvTypeSpec;

import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextField;
import java.awt.BorderLayout;
import java.awt.Component;
import java.util.Optional;

/**
 * Shared column-type selector used by CSV import and Modify Table. It offers a base-type
 * dropdown, parameter fields (including free decimal precision/scale), and an optional
 * custom SQL type fallback so existing types outside the dropdown round-trip unchanged.
 */
final class SqlTypeDialog {

    private static final String CUSTOM_LABEL = "Custom SQL type…";

    private SqlTypeDialog() {
    }

    static Optional<String> edit(Component parent, String initialSql, boolean allowCustom) {
        JDialog dialog = Dialogs.modal(parent, "Column Type");
        JComboBox<String> typeCombo = new JComboBox<>();
        for (CsvTypeSpec.Base base : CsvTypeSpec.Base.values()) {
            typeCombo.addItem(baseLabel(base));
        }
        if (allowCustom) {
            typeCombo.addItem(CUSTOM_LABEL);
        }
        JTextField lengthField = new JTextField(8);
        JTextField precisionField = new JTextField(8);
        JTextField scaleField = new JTextField(8);
        JTextField customField = new JTextField(24);

        lengthField.setText("0");
        precisionField.setText("10");
        scaleField.setText("2");
        String initial = initialSql == null ? "" : initialSql.trim();
        boolean parsed = false;
        if (!initial.isBlank()) {
            try {
                CsvTypeSpec spec = CsvTypeSpec.parse(initial);
                typeCombo.setSelectedItem(baseLabel(spec.base()));
                switch (spec.base()) {
                    case VARCHAR, CHAR -> lengthField.setText(String.valueOf(spec.length()));
                    case DECIMAL -> {
                        precisionField.setText(String.valueOf(spec.precision()));
                        scaleField.setText(String.valueOf(spec.scale()));
                    }
                    default -> {
                        // no parameters
                    }
                }
                parsed = true;
            } catch (IllegalArgumentException ignored) {
                // Existing arbitrary type: keep it as custom when allowed.
            }
        }
        if (!parsed && allowCustom) {
            typeCombo.setSelectedItem(CUSTOM_LABEL);
            customField.setText(initial);
        }

        FormLayout form = new FormLayout();
        form.setBorder(UiSizing.emptyBorder(10, 10, 4, 10));
        form.addRow("type", "Type:", typeCombo, null);
        form.addRow("length", "Length:", lengthField, null);
        form.addRow("precision", "Precision:", precisionField, null);
        form.addRow("scale", "Scale:", scaleField, null);
        form.addRow("custom", "Custom SQL:", customField, null);

        Runnable syncFields = () -> {
            String selected = (String) typeCombo.getSelectedItem();
            boolean custom = CUSTOM_LABEL.equals(selected);
            boolean length = !custom && (CsvTypeSpec.Base.VARCHAR.name().equals(selected)
                    || CsvTypeSpec.Base.CHAR.name().equals(selected));
            boolean decimal = !custom && CsvTypeSpec.Base.DECIMAL.name().equals(selected);
            form.setFieldEnabled("length", length);
            form.setFieldEnabled("precision", decimal);
            form.setFieldEnabled("scale", decimal);
            form.setFieldEnabled("custom", custom);
            if (decimal && precisionField.getText().isBlank()) {
                precisionField.setText("10");
            }
            if (decimal && scaleField.getText().isBlank()) {
                scaleField.setText("2");
            }
            if (length && lengthField.getText().isBlank()) {
                lengthField.setText(CsvTypeSpec.Base.CHAR.name().equals(selected) ? "255" : "0");
            }
        };
        typeCombo.addActionListener(e -> syncFields.run());
        syncFields.run();

        JButton ok = new JButton("OK");
        JButton cancel = new JButton("Cancel");
        final String[] result = {null};
        Runnable accept = () -> {
            form.clearErrors();
            try {
                String selected = (String) typeCombo.getSelectedItem();
                String sql;
                if (CUSTOM_LABEL.equals(selected)) {
                    sql = customField.getText().trim();
                    if (sql.isEmpty()) {
                        throw new IllegalArgumentException("Enter a custom SQL type");
                    }
                } else {
                    CsvTypeSpec.Base base = CsvTypeSpec.Base.valueOf(selected.replace(' ', '_'));
                    sql = switch (base) {
                        case VARCHAR -> new CsvTypeSpec(base, intField(lengthField, "length", "Length"), 0, 0).sql();
                        case CHAR -> new CsvTypeSpec(base, intField(lengthField, "length", "Length"), 0, 0).sql();
                        case DECIMAL -> new CsvTypeSpec(base, 0,
                                intField(precisionField, "precision", "Precision"),
                                intField(scaleField, "scale", "Scale")).sql();
                        default -> CsvTypeSpec.of(base).sql();
                    };
                }
                result[0] = sql;
                dialog.dispose();
            } catch (IllegalArgumentException e) {
                String fieldId = e.getMessage() != null && e.getMessage().startsWith("Precision") ? "precision"
                        : e.getMessage() != null && e.getMessage().startsWith("Scale") ? "scale"
                        : e.getMessage() != null && e.getMessage().startsWith("Length") ? "length"
                        : e.getMessage() != null && e.getMessage().startsWith("Enter a custom") ? "custom"
                        : null;
                if (fieldId != null) {
                    form.setFieldError(fieldId, e.getMessage());
                    form.focusFirstInvalid();
                } else {
                    form.setGeneralError(e.getMessage());
                }
            }
        };
        ok.addActionListener(e -> accept.run());
        cancel.addActionListener(e -> dialog.dispose());
        DialogButtons.setDefaultButton(dialog.getRootPane(), ok);
        JPanel buttons = DialogButtons.panel(DialogButtons.primary(ok), DialogButtons.cancel(cancel));
        JScrollPane scroll = new JScrollPane(form);
        scroll.setBorder(null);
        JPanel content = new JPanel(new BorderLayout());
        content.add(scroll, BorderLayout.CENTER);
        content.add(buttons, BorderLayout.SOUTH);
        dialog.setContentPane(content);
        UiSizing.fitWindow(dialog, UiSizing.logicalDimension(360, 240),
                UiSizing.logicalDimension(460, 330));
        dialog.setResizable(false);
        Dialogs.installKeyboard(dialog.getRootPane(), ok, dialog::dispose);
        Dialogs.firstFocus(dialog, typeCombo);
        dialog.setLocationRelativeTo(parent);
        if (!java.awt.GraphicsEnvironment.isHeadless()) {
            dialog.setVisible(true);
        }
        dialog.dispose();
        return Optional.ofNullable(result[0]);
    }

    private static int intField(JTextField field, String id, String label) {
        try {
            return Integer.parseInt(field.getText().trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(label + " must be a whole number");
        }
    }

    private static String baseLabel(CsvTypeSpec.Base base) {
        return base.name().replace('_', ' ');
    }
}
